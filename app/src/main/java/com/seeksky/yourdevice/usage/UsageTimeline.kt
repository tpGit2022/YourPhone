package com.seeksky.yourdevice.usage

import java.io.Serializable

internal enum class UsageEventKind {
    RESUMED, PAUSED, SCREEN_ON, SCREEN_OFF, LOCKED, UNLOCKED, SHUTDOWN, STARTUP, STOPPED,
}

internal data class UsageEvent(
    val time: Long,
    val kind: UsageEventKind,
    val packageName: String? = null,
    val activity: String? = null,
)

internal data class UsageInterval(val start: Long, val end: Long) {
    val duration: Long get() = end - start
}

internal data class UsageCoverage(val start: Long, val end: Long)

internal data class UsageTimeline(
    val apps: Map<String, List<UsageInterval>>,
    val screenEvents: List<UsageEvent>,
    val screenDuration: Long,
)

internal data class UsageAppKey(val userId: Int, val packageName: String) : Serializable

internal data class AppUsage(
    val key: UsageAppKey,
    val label: String,
    val spaceLabel: String?,
    val intervals: List<UsageInterval>,
) {
    val duration = intervals.sumOf { it.duration }
}

internal fun mergedAppUsage(
    timelines: Map<Int, UsageTimeline>,
    localUserId: Int,
    label: (UsageAppKey) -> String,
): List<AppUsage> {
    val cloneCounts = timelines.asSequence().filter { it.key != localUserId }
        .flatMap { it.value.apps.keys.asSequence() }.groupingBy { it }.eachCount()
    return timelines.flatMap { (userId, timeline) ->
        timeline.apps.map { (packageName, intervals) ->
            val key = UsageAppKey(userId, packageName)
            val clones = cloneCounts[packageName] ?: 0
            val spaceLabel = when {
                userId != localUserId -> if (clones > 1) "分身 $userId" else "分身"
                clones > 0 -> if (localUserId == 0) "机主" else "当前空间"
                else -> null
            }
            AppUsage(key, label(key), spaceLabel, intervals)
        }
    }.sortedWith(compareByDescending<AppUsage> { it.duration }
        .thenBy { it.label }.thenBy { it.key.packageName }.thenBy { it.key.userId })
}

private const val ACTIVITY_HANDOFF_MILLIS = 1_000L

internal fun buildArchivedTimeline(
    coverage: List<UsageCoverage>,
    day: UsageCoverage,
    contextStart: Long,
    readEvents: (start: Long, end: Long) -> List<UsageEvent>,
): UsageTimeline {
    val apps = mutableMapOf<String, MutableList<UsageInterval>>()
    val screenEvents = mutableListOf<UsageEvent>()
    var screenDuration = 0L
    for ((start, end) in coverage) {
        val sliceEnd = minOf(day.end, end)
        val slice = buildUsageTimeline(readEvents(maxOf(start, contextStart), sliceEnd), day.start, sliceEnd)
        for ((name, intervals) in slice.apps) apps.getOrPut(name, ::mutableListOf).addAll(intervals)
        screenEvents.addAll(slice.screenEvents)
        screenDuration += slice.screenDuration
    }
    return UsageTimeline(apps, screenEvents, screenDuration)
}

internal fun buildUsageTimeline(events: List<UsageEvent>, dayStart: Long, end: Long): UsageTimeline {
    val resumed = mutableMapOf<String, MutableSet<String?>>()
    val appStarts = mutableMapOf<String, Long>()
    val appIntervals = mutableMapOf<String, MutableList<UsageInterval>>()
    val screenEvents = mutableListOf<UsageEvent>()
    var lastPausedPackage: String? = null
    var screenOn: Boolean? = null
    var locked: Boolean? = null
    var screenStart: Long? = null
    var screenDuration = 0L

    fun screenUsable() = screenOn == true && locked != true

    fun finishApp(packageName: String, time: Long): Boolean {
        val start = appStarts.remove(packageName)?.coerceAtLeast(dayStart) ?: return false
        if (time <= start) return false
        val intervals = appIntervals.getOrPut(packageName, ::mutableListOf)
        if (intervals.lastOrNull()?.start == start) intervals.removeAt(intervals.lastIndex)
        intervals.add(UsageInterval(start, time))
        return true
    }

    fun finishApps(time: Long) {
        appStarts.keys.toList().forEach { finishApp(it, time) }
    }

    fun finishScreen(time: Long) {
        screenStart?.let { screenDuration += (time - it.coerceAtLeast(dayStart)).coerceAtLeast(0L) }
        screenStart = null
    }

    fun updateScreen(event: UsageEvent) {
        val wasUsable = screenUsable()
        when (event.kind) {
            UsageEventKind.SCREEN_ON -> {
                if (screenOn == true) return
                screenOn = true
                screenStart = event.time
            }
            UsageEventKind.SCREEN_OFF -> {
                if (screenOn == false) return
                screenOn = false
                finishScreen(event.time)
            }
            UsageEventKind.LOCKED, UsageEventKind.UNLOCKED -> {
                val isLocked = event.kind == UsageEventKind.LOCKED
                if (locked == isLocked) return
                locked = isLocked
            }
            else -> error("Expected a screen event")
        }
        if (event.time >= dayStart) screenEvents.add(event)
        if (wasUsable != screenUsable()) {
            lastPausedPackage = null
            if (wasUsable) finishApps(event.time)
            else resumed.keys.forEach { appStarts[it] = event.time }
        }
    }

    for (event in events.sortedBy { it.time }) {
        if (event.time >= end) break
        when (event.kind) {
            UsageEventKind.RESUMED -> {
                val packageName = event.packageName ?: continue
                resumed.getOrPut(packageName, ::mutableSetOf).add(event.activity)
                if (screenUsable() && packageName !in appStarts) {
                    val intervals = appIntervals[packageName]
                    val previous = intervals?.lastOrNull()
                    // Adjacent activities in the same app can pause and resume a few frames apart.
                    val start = if (lastPausedPackage == packageName && previous != null &&
                        event.time - previous.end <= ACTIVITY_HANDOFF_MILLIS
                    ) {
                        previous.start
                    } else {
                        event.time
                    }
                    appStarts[packageName] = start
                }
                lastPausedPackage = null
            }
            UsageEventKind.PAUSED, UsageEventKind.STOPPED -> {
                val packageName = event.packageName ?: continue
                val activities = resumed[packageName] ?: continue
                activities.remove(event.activity)
                if (activities.isEmpty()) {
                    resumed.remove(packageName)
                    val finished = finishApp(packageName, event.time)
                    lastPausedPackage = packageName.takeIf { finished && resumed.isEmpty() }
                }
            }
            UsageEventKind.SCREEN_ON, UsageEventKind.SCREEN_OFF,
            UsageEventKind.LOCKED, UsageEventKind.UNLOCKED -> updateScreen(event)
            UsageEventKind.SHUTDOWN, UsageEventKind.STARTUP -> {
                if (event.kind == UsageEventKind.SHUTDOWN) {
                    finishApps(event.time)
                    finishScreen(event.time)
                }
                // A startup without a preceding shutdown leaves the end time of open intervals unknown.
                resumed.clear()
                appStarts.clear()
                screenStart = null
                screenOn = null
                locked = null
                lastPausedPackage = null
            }
        }
    }
    finishApps(end)
    finishScreen(end)
    return UsageTimeline(appIntervals, screenEvents, screenDuration)
}
