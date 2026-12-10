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
import com.seeksky.yourdevice.PER_USER_UID_RANGE
import com.seeksky.yourdevice.readCloneParents
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

internal enum class UsageSyncStatus { UP_TO_DATE, ACCESS_REQUIRED, UNAVAILABLE }
internal enum class CloneUsageStatus { UP_TO_DATE, NEEDS_SHIZUKU, UNAVAILABLE }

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
        val partialScreenDay: Boolean,
        val syncStatus: UsageSyncStatus,
        val cloneStatus: CloneUsageStatus?,
    ) : UsageLoad
}

private const val TAG = "UsageHistory"
private const val SYNC_THROTTLE_MS = 30_000L
private val localUserId = Process.myUid() / PER_USER_UID_RANGE
private val archiveLock = Mutex()
private var archive: UsageArchive? = null
private var lastQueryElapsed: Long? = null
private var lastCloneQueryElapsed: Long? = null

private fun usageArchive(context: Context): UsageArchive =
    archive ?: UsageArchive(context.applicationContext, localUserId).also { archive = it }

internal suspend fun syncUsageHistory(context: Context, scheduleBackground: Boolean = true): UsageSyncStatus =
    withContext(Dispatchers.IO) {
        archiveLock.withLock {
            val status = synchronizeUsage(context, force = false, scheduleBackground = scheduleBackground)
            if (status != UsageSyncStatus.ACCESS_REQUIRED) synchronizeClones(context, force = false)
            status
        }
    }

internal suspend fun readUsage(context: Context, date: LocalDate, forceSync: Boolean): UsageLoad = withContext(Dispatchers.IO) {
    archiveLock.withLock {
        val syncStatus = synchronizeUsage(context, forceSync, scheduleBackground = true)
        val cloneStatus = if (syncStatus == UsageSyncStatus.ACCESS_REQUIRED) null else synchronizeClones(context, forceSync)
        try {
            val store = usageArchive(context)
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val today = now.atZone(zone).toLocalDate()
            val day = UsageCoverage(
                date.atStartOfDay(zone).toInstant().toEpochMilli(),
                minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), now.toEpochMilli()),
            )
            val coverage = if (day.end > day.start) store.coverage(day.start, day.end) else emptyMap()
            val contextStart = date.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
            val timelines = coverage.mapValues { (userId, ranges) ->
                buildArchivedTimeline(ranges, day, contextStart) { start, end -> store.events(userId, start, end) }
            }
            val apps = mergedAppUsage(timelines, localUserId) { (userId, name) ->
                ensureActive()
                packageLabel(context.packageManager, name) ?: store.label(userId, name) ?: store.label(localUserId, name) ?: name
            }
            val screen = timelines[localUserId]
            fun partial(ranges: List<UsageCoverage>) = ranges.isNotEmpty() &&
                (ranges.size > 1 || ranges.first().start > day.start || (date < today && ranges.last().end < day.end))
            val partialApps = coverage.values.any { ranges ->
                partial(ranges)
            }
            UsageLoad.Ready(
                apps, screen?.screenEvents.orEmpty().asReversed(), screen?.screenDuration ?: 0L, zone,
                store.latestArchivedTime(localUserId), coverage.isNotEmpty(), partialApps, partial(coverage[localUserId].orEmpty()),
                syncStatus, cloneStatus,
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
        val synced = archiveUsage(context, localUserId) { start, end ->
            val coroutine = currentCoroutineContext()
            manager.queryEvents(start, end)?.let { readUsageBatch(it, start, end) { coroutine.ensureActive() } }
        }
        if (!synced) return UsageSyncStatus.UNAVAILABLE
        lastQueryElapsed = SystemClock.elapsedRealtime()
        UsageSyncStatus.UP_TO_DATE
    } catch (_: SecurityException) {
        UsageSyncStatus.ACCESS_REQUIRED
    } catch (error: SQLiteException) {
        Log.w(TAG, "Could not archive usage events", error)
        UsageSyncStatus.UNAVAILABLE
    }
}

private suspend fun synchronizeClones(context: Context, force: Boolean): CloneUsageStatus {
    val authorized = runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    if (!authorized) {
        lastCloneQueryElapsed = null
        return CloneUsageStatus.NEEDS_SHIZUKU
    }
    if (!force && lastCloneQueryElapsed?.let { SystemClock.elapsedRealtime() - it < SYNC_THROTTLE_MS } == true) {
        return CloneUsageStatus.UP_TO_DATE
    }
    return try {
        val clones = readCloneParents().filterValues { it == localUserId }.keys
        val synced = clones.isEmpty() || withCloneUsageService(context) { service ->
            var complete = true
            for (userId in clones) {
                if (!archiveUsage(context, userId) { start, end -> service.readRange(userId, start, end) }) complete = false
            }
            complete
        }
        if (!synced) return CloneUsageStatus.UNAVAILABLE
        lastCloneQueryElapsed = SystemClock.elapsedRealtime()
        CloneUsageStatus.UP_TO_DATE
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "Could not synchronize clone usage", error)
        CloneUsageStatus.UNAVAILABLE
    }
}

private suspend fun ICloneUsage.readRange(userId: Int, start: Long, end: Long): UsageBatch? {
    var firstEventTime: Long? = null
    val events = mutableListOf<UsageEvent>()
    var from = start
    while (from < end) {
        currentCoroutineContext().ensureActive()
        val until = minOf(end, from + TimeUnit.DAYS.toMillis(1))
        val batch = readBatch(userId, from, until)
        if (batch != null) {
            if (firstEventTime == null) firstEventTime = batch.firstEventTime
            events.addAll(batch.events)
        }
        from = until
    }
    return firstEventTime?.let { UsageBatch(it, events) }
}

private suspend fun archiveUsage(
    context: Context,
    userId: Int,
    read: suspend (start: Long, end: Long) -> UsageBatch?,
): Boolean {
    val store = usageArchive(context)
    val end = System.currentTimeMillis()
    val earliest = (end - TimeUnit.DAYS.toMillis(30)).coerceAtLeast(0L)
    val previousEnd = store.latestArchivedTime(userId)?.takeIf { it <= end }
    // Older archives omitted ACTIVITY_STOPPED, including events before the usual overlap window.
    val backfillStoppedEvents = !store.hasBackfilledStoppedEvents(userId)
    val overlapStart = if (backfillStoppedEvents || previousEnd == null) earliest
        else (previousEnd - TimeUnit.DAYS.toMillis(1)).coerceAtLeast(earliest)
    var batch = read(overlapStart, end) ?: return false
    // After a quiet stretch, check the rest of the retained history before recording a gap.
    if (previousEnd != null && overlapStart > earliest && batch.firstEventTime?.let { it > previousEnd } == true) {
        batch = read(earliest, end) ?: return false
    }
    batch.firstEventTime?.let { start ->
        val packages = context.packageManager
        val labels = batch.events.asSequence().filter { it.kind == UsageEventKind.RESUMED }
            .mapNotNull { it.packageName }.distinct()
            .mapNotNull { name -> packageLabel(packages, name)?.let { name to it } }.toMap()
        currentCoroutineContext().ensureActive()
        store.append(userId, batch.events, labels, UsageCoverage(start, end), stoppedEventsBackfilled = backfillStoppedEvents)
    }
    return true
}

internal data class UsageBatch(val firstEventTime: Long?, val events: List<UsageEvent>)

internal fun readUsageBatch(history: UsageEvents, start: Long, end: Long, ensureActive: () -> Unit = {}): UsageBatch {
    var firstEventTime: Long? = null
    val events = mutableListOf<UsageEvent>()
    val event = UsageEvents.Event()
    while (history.getNextEvent(event)) {
        ensureActive()
        val time = event.timeStamp
        if (time < start || time >= end) continue
        firstEventTime = minOf(firstEventTime ?: time, time)
        val kind = when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventKind.RESUMED
            UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventKind.PAUSED
            UsageEvents.Event.ACTIVITY_STOPPED -> UsageEventKind.STOPPED
            UsageEvents.Event.SCREEN_INTERACTIVE -> UsageEventKind.SCREEN_ON
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageEventKind.SCREEN_OFF
            UsageEvents.Event.KEYGUARD_SHOWN -> UsageEventKind.LOCKED
            UsageEvents.Event.KEYGUARD_HIDDEN -> UsageEventKind.UNLOCKED
            UsageEvents.Event.DEVICE_SHUTDOWN -> UsageEventKind.SHUTDOWN
            UsageEvents.Event.DEVICE_STARTUP -> UsageEventKind.STARTUP
            else -> continue
        }
        val isActivity = kind == UsageEventKind.RESUMED || kind == UsageEventKind.PAUSED || kind == UsageEventKind.STOPPED
        events.add(UsageEvent(time, kind, event.packageName.takeIf { isActivity }, event.className.takeIf { isActivity }))
    }
    return UsageBatch(firstEventTime, events)
}

private fun packageLabel(packages: PackageManager, name: String): String? = try {
    packages.getApplicationLabel(packages.getApplicationInfo(name, 0)).toString().takeIf { it.isNotBlank() }
} catch (_: PackageManager.NameNotFoundException) {
    null
} catch (_: RuntimeException) {
    null
}
