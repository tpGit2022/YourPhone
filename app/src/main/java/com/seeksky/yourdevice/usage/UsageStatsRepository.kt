package com.seeksky.yourdevice.usage

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class AppUsage(val packageName: String, val label: String, val intervals: List<UsageInterval>) {
    val duration = intervals.sumOf { it.duration }
}

internal enum class UsageSyncStatus { UP_TO_DATE, ACCESS_REQUIRED, UNAVAILABLE }

internal sealed interface UsageLoad {
    data object Loading : UsageLoad
    data object Unavailable : UsageLoad
    data class Ready(
        val apps: List<AppUsage>,
        val screenEvents: List<UsageEvent>,
        val screenDuration: Long,
        val zone: ZoneId,
        val lastArchivedTime: Long?,
        val hasHistory: Boolean,
        val partialDay: Boolean,
        val syncStatus: UsageSyncStatus,
    ) : UsageLoad
}

private const val TAG = "UsageHistory"
private const val SYNC_THROTTLE_MS = 30_000L
private val archiveLock = Mutex()
private var archive: UsageArchive? = null
private var lastQueryElapsed: Long? = null

private fun usageArchive(context: Context): UsageArchive =
    archive ?: UsageArchive(context.applicationContext).also { archive = it }

internal suspend fun syncUsageHistory(context: Context, scheduleBackground: Boolean = true): UsageSyncStatus =
    withContext(Dispatchers.IO) {
        archiveLock.withLock { synchronizeUsage(context, force = false, scheduleBackground = scheduleBackground) }
    }

internal suspend fun readUsage(context: Context, date: LocalDate, forceSync: Boolean): UsageLoad = withContext(Dispatchers.IO) {
    archiveLock.withLock {
        val syncStatus = synchronizeUsage(context, forceSync, scheduleBackground = true)
        try {
            val store = usageArchive(context)
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val today = now.atZone(zone).toLocalDate()
            val day = UsageCoverage(
                date.atStartOfDay(zone).toInstant().toEpochMilli(),
                minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), now.toEpochMilli()),
            )
            val coverage = if (day.end > day.start) store.coverage(day.start, day.end) else emptyList()
            val contextStart = date.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
            val timeline = buildArchivedTimeline(coverage, day, contextStart, store::events)
            val apps = timeline.apps.map { (name, intervals) ->
                ensureActive()
                val label = packageLabel(context.packageManager, name) ?: store.label(name) ?: name
                AppUsage(name, label, intervals)
            }.sortedWith(compareByDescending<AppUsage> { it.duration }.thenBy { it.label }.thenBy { it.packageName })
            val partial = coverage.firstOrNull()?.let {
                coverage.size > 1 || it.start > day.start || (date < today && it.end < day.end)
            } ?: false
            UsageLoad.Ready(
                apps, timeline.screenEvents.asReversed(), timeline.screenDuration, zone,
                store.latestArchivedTime(), coverage.isNotEmpty(), partial, syncStatus,
            )
        } catch (error: SQLiteException) {
            Log.w(TAG, "Could not read usage history", error)
            UsageLoad.Unavailable
        }
    }
}

private suspend fun synchronizeUsage(context: Context, force: Boolean, scheduleBackground: Boolean): UsageSyncStatus {
    val appOps = context.getSystemService(AppOpsManager::class.java) ?: return UsageSyncStatus.UNAVAILABLE
    val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    val allowed = mode == AppOpsManager.MODE_ALLOWED || (mode == AppOpsManager.MODE_DEFAULT &&
        context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED)
    if (!allowed) {
        lastQueryElapsed = null
        return UsageSyncStatus.ACCESS_REQUIRED
    }
    if (scheduleBackground) scheduleUsageJob(context)

    val nowElapsed = SystemClock.elapsedRealtime()
    if (!force && lastQueryElapsed?.let { nowElapsed - it < SYNC_THROTTLE_MS } == true) {
        return UsageSyncStatus.UP_TO_DATE
    }
    val manager = context.getSystemService(UsageStatsManager::class.java) ?: return UsageSyncStatus.UNAVAILABLE
    if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return UsageSyncStatus.UNAVAILABLE

    return try {
        val store = usageArchive(context)
        val end = System.currentTimeMillis()
        val earliest = (end - TimeUnit.DAYS.toMillis(30)).coerceAtLeast(0L)
        val previousEnd = store.latestArchivedTime()?.takeIf { it <= end }
        val overlapStart = previousEnd?.minus(TimeUnit.DAYS.toMillis(1))?.coerceAtLeast(earliest) ?: earliest
        var batch = readSystemEvents(manager, overlapStart, end) ?: return UsageSyncStatus.UNAVAILABLE
        // After a quiet stretch, check the rest of the retained history before recording a gap.
        if (previousEnd != null && overlapStart > earliest && batch.firstEventTime?.let { it > previousEnd } == true) {
            batch = readSystemEvents(manager, earliest, end) ?: return UsageSyncStatus.UNAVAILABLE
        }
        batch.firstEventTime?.let { start ->
            val packages = context.packageManager
            val labels = batch.events.asSequence().filter { it.kind == UsageEventKind.RESUMED }
                .mapNotNull { it.packageName }.distinct()
                .mapNotNull { name -> packageLabel(packages, name)?.let { name to it } }.toMap()
            currentCoroutineContext().ensureActive()
            store.append(batch.events, labels, UsageCoverage(start, end))
        }
        lastQueryElapsed = SystemClock.elapsedRealtime()
        UsageSyncStatus.UP_TO_DATE
    } catch (_: SecurityException) {
        UsageSyncStatus.ACCESS_REQUIRED
    } catch (error: SQLiteException) {
        Log.w(TAG, "Could not archive usage events", error)
        UsageSyncStatus.UNAVAILABLE
    }
}

private data class UsageBatch(val firstEventTime: Long?, val events: List<UsageEvent>)

private suspend fun readSystemEvents(manager: UsageStatsManager, start: Long, end: Long): UsageBatch? {
    val history = manager.queryEvents(start, end) ?: return null
    var firstEventTime: Long? = null
    val events = mutableListOf<UsageEvent>()
    val event = UsageEvents.Event()
    val coroutine = currentCoroutineContext()
    while (history.getNextEvent(event)) {
        coroutine.ensureActive()
        val time = event.timeStamp
        if (time < start || time >= end) continue
        firstEventTime = minOf(firstEventTime ?: time, time)
        val kind = when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventKind.RESUMED
            UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventKind.PAUSED
            UsageEvents.Event.SCREEN_INTERACTIVE -> UsageEventKind.SCREEN_ON
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageEventKind.SCREEN_OFF
            UsageEvents.Event.KEYGUARD_SHOWN -> UsageEventKind.LOCKED
            UsageEvents.Event.KEYGUARD_HIDDEN -> UsageEventKind.UNLOCKED
            UsageEvents.Event.DEVICE_SHUTDOWN -> UsageEventKind.SHUTDOWN
            UsageEvents.Event.DEVICE_STARTUP -> UsageEventKind.STARTUP
            else -> continue
        }
        val isActivity = kind == UsageEventKind.RESUMED || kind == UsageEventKind.PAUSED
        events.add(UsageEvent(time, kind, event.packageName.takeIf { isActivity }, event.className.takeIf { isActivity }))
    }
    return UsageBatch(firstEventTime, events)
}

private fun packageLabel(packages: PackageManager, name: String): String? = try {
    packages.getApplicationLabel(packages.getApplicationInfo(name, 0)).toString().takeIf { it.isNotBlank() }
} catch (_: PackageManager.NameNotFoundException) {
    null
}
