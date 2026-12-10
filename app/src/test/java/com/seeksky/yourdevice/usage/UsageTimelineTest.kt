package com.seeksky.yourdevice.usage

import com.seeksky.yourdevice.usage.UsageEventKind.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UsageTimelineTest {
    @Test
    fun clipsSessionsAtMidnightAndDoesNotRepeatPriorDayEvents() {
        val events = listOf(
            UsageEvent(1_000, SCREEN_ON),
            UsageEvent(2_000, UNLOCKED),
            UsageEvent(3_000, RESUMED, "reader", "Book"),
            UsageEvent(12_000, PAUSED, "reader", "Book"),
            UsageEvent(13_000, SCREEN_OFF),
        )

        val firstDay = buildUsageTimeline(events, dayStart = 0, end = 10_000)
        val secondDay = buildUsageTimeline(events, dayStart = 10_000, end = 20_000)

        assertEquals(listOf(UsageInterval(3_000, 10_000)), firstDay.apps.getValue("reader"))
        assertEquals(listOf(UsageInterval(10_000, 12_000)), secondDay.apps.getValue("reader"))
        assertEquals(9_000L, firstDay.screenDuration)
        assertEquals(3_000L, secondDay.screenDuration)
        assertEquals(listOf(SCREEN_OFF), secondDay.screenEvents.map { it.kind })
    }

    @Test
    fun lockScreenWakeupsAddScreenTimeWithoutCountingAsAppUsageOrUnlocks() {
        val timeline = buildUsageTimeline(
            listOf(
                UsageEvent(1_000, SCREEN_ON),
                UsageEvent(1_500, LOCKED),
                UsageEvent(2_000, RESUMED, "reader", "Book"),
                UsageEvent(3_000, SCREEN_OFF),
                UsageEvent(4_000, SCREEN_ON),
                UsageEvent(5_000, UNLOCKED),
                UsageEvent(5_100, UNLOCKED),
                UsageEvent(6_000, LOCKED),
                UsageEvent(8_000, SCREEN_OFF),
            ),
            dayStart = 0,
            end = 10_000,
        )

        assertEquals(6_000L, timeline.screenDuration)
        assertEquals(listOf(UsageInterval(5_000, 6_000)), timeline.apps.getValue("reader"))
        assertEquals(listOf(5_000L), timeline.screenEvents.filter { it.kind == UNLOCKED }.map { it.time })
    }

    @Test
    fun mergesActivityHandoffsButKeepsBriefSwitchesToAnotherAppSeparate() {
        val timeline = buildUsageTimeline(
            listOf(
                UsageEvent(1_000, SCREEN_ON),
                UsageEvent(2_000, RESUMED, "reader", "Library"),
                UsageEvent(4_000, PAUSED, "reader", "Library"),
                UsageEvent(4_200, RESUMED, "reader", "Book"),
                UsageEvent(5_000, RESUMED, "reader", "Search"),
                UsageEvent(5_100, PAUSED, "reader", "Book"),
                UsageEvent(6_000, PAUSED, "reader", "Search"),
                UsageEvent(6_100, RESUMED, "notes", "Editor"),
                UsageEvent(6_200, PAUSED, "notes", "Editor"),
                UsageEvent(6_300, RESUMED, "reader", "Search"),
                UsageEvent(7_000, SCREEN_OFF),
            ),
            dayStart = 0,
            end = 10_000,
        )

        assertEquals(listOf(UsageInterval(2_000, 6_000), UsageInterval(6_300, 7_000)), timeline.apps.getValue("reader"))
        assertEquals(listOf(UsageInterval(6_100, 6_200)), timeline.apps.getValue("notes"))
    }

    @Test
    fun stoppedWithoutPauseEndsUsageAndDoesNotRestartOnUnlockOrTheNextDay() {
        val events = listOf(
            UsageEvent(1_000, SCREEN_ON),
            UsageEvent(2_000, RESUMED, "map", "Map"),
            UsageEvent(4_000, STOPPED, "map", "Map"),
            UsageEvent(4_000, RESUMED, "launcher", "Home"),
            UsageEvent(4_500, LOCKED),
            UsageEvent(5_000, SCREEN_OFF),
            UsageEvent(7_000, SCREEN_ON),
            UsageEvent(8_000, UNLOCKED),
        )

        assertEquals(listOf(UsageInterval(2_000, 4_000)), buildUsageTimeline(events, 0, 6_000).apps.getValue("map"))
        assertFalse(buildUsageTimeline(events, 6_000, 10_000).apps.containsKey("map"))
    }

    @Test
    fun stopAfterPauseKeepsAnotherActivityOfTheSameAppRunning() {
        val events = listOf(
            UsageEvent(1_000, SCREEN_ON),
            UsageEvent(2_000, RESUMED, "reader", "Library"),
            UsageEvent(2_500, RESUMED, "reader", "Book"),
            UsageEvent(3_000, PAUSED, "reader", "Library"),
            UsageEvent(4_000, STOPPED, "reader", "Library"),
            UsageEvent(6_000, PAUSED, "reader", "Book"),
            UsageEvent(7_000, STOPPED, "reader", "Book"),
        )

        assertEquals(listOf(UsageInterval(2_000, 6_000)), buildUsageTimeline(events, 0, 10_000).apps.getValue("reader"))
    }

    @Test
    fun restartDoesNotExtendOpenIntervalsAcrossAnUnknownShutdown() {
        val timeline = buildUsageTimeline(
            listOf(
                UsageEvent(1_000, SCREEN_ON),
                UsageEvent(2_000, RESUMED, "reader", "Book"),
                UsageEvent(10_000, STARTUP),
                UsageEvent(12_000, SCREEN_ON),
                UsageEvent(13_000, RESUMED, "notes", "Editor"),
                UsageEvent(16_000, SHUTDOWN),
            ),
            dayStart = 0,
            end = 20_000,
        )

        assertFalse(timeline.apps.containsKey("reader"))
        assertEquals(listOf(UsageInterval(13_000, 16_000)), timeline.apps.getValue("notes"))
        assertEquals(4_000L, timeline.screenDuration)
    }

    @Test
    fun readsArchivedEventsBeforeMidnightToRestoreTheStartingState() {
        val archive = listOf(
            UsageEvent(1_000, SCREEN_ON),
            UsageEvent(2_000, RESUMED, "reader", "Book"),
            UsageEvent(6_000, LOCKED),
            UsageEvent(7_000, SCREEN_OFF),
        )

        val timeline = buildArchivedTimeline(
            listOf(UsageCoverage(1_000, 10_000)),
            day = UsageCoverage(5_000, 10_000),
            contextStart = 0,
        ) { start, end -> archive.filter { it.time in start until end } }

        assertEquals(listOf(UsageInterval(5_000, 6_000)), timeline.apps.getValue("reader"))
        assertEquals(2_000L, timeline.screenDuration)
        assertEquals(listOf(LOCKED, SCREEN_OFF), timeline.screenEvents.map { it.kind })
    }

    @Test
    fun doesNotCarryOpenSessionsAcrossMissingArchiveCoverage() {
        val archive = listOf(
            UsageEvent(1_000, SCREEN_ON),
            UsageEvent(2_000, RESUMED, "reader", "Book"),
            UsageEvent(8_000, SCREEN_ON),
            UsageEvent(9_000, UNLOCKED),
            UsageEvent(10_000, SCREEN_OFF),
        )

        val timeline = buildArchivedTimeline(
            listOf(UsageCoverage(1_000, 4_000), UsageCoverage(8_000, 12_000)),
            day = UsageCoverage(0, 12_000),
            contextStart = 0,
        ) { start, end -> archive.filter { it.time in start until end } }

        assertEquals(listOf(UsageInterval(2_000, 4_000)), timeline.apps.getValue("reader"))
        assertEquals(5_000L, timeline.screenDuration)
        assertEquals(listOf(SCREEN_ON, SCREEN_ON, UNLOCKED, SCREEN_OFF), timeline.screenEvents.map { it.kind })
    }

    @Test
    fun samePackageInOwnerAndCloneKeepsSeparateDurationsAndDetails() {
        val owner = UsageTimeline(mapOf("reader" to listOf(UsageInterval(1_000, 7_000))), emptyList(), 0)
        val clone = UsageTimeline(mapOf("reader" to listOf(UsageInterval(2_000, 4_000))), emptyList(), 0)

        val rows = mergedAppUsage(mapOf(0 to owner, 128 to clone), localUserId = 0) { "阅读" }

        assertEquals(listOf(UsageAppKey(0, "reader"), UsageAppKey(128, "reader")), rows.map { it.key })
        assertEquals(listOf("机主", "分身"), rows.map { it.spaceLabel })
        assertEquals(listOf(6_000L, 2_000L), rows.map { it.duration })
        assertEquals(listOf(UsageInterval(2_000, 4_000)), rows.last().intervals)
    }
}
