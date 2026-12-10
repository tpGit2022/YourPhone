package com.seeksky.yourdevice

import com.seeksky.yourdevice.gestures.GestureAction
import com.seeksky.yourdevice.gestures.GestureRunControl
import com.seeksky.yourdevice.gestures.GestureRunState
import com.seeksky.yourdevice.gestures.GestureScreen
import com.seeksky.yourdevice.gestures.GestureScript
import com.seeksky.yourdevice.gestures.GestureSettings
import com.seeksky.yourdevice.gestures.GestureStep
import com.seeksky.yourdevice.gestures.GestureTouchCapture
import com.seeksky.yourdevice.gestures.ScreenPoint
import com.seeksky.yourdevice.gestures.forPlayback
import kotlin.random.Random
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureScriptTest {
    @Test
    fun `new swipe markers stay on a wide screen`() {
        val screen = GestureScreen(2664, 900, 1)
        val steps = List(8) { screen.newStep(GestureAction.SWIPE, it) }
        GestureScript(screen = screen, steps = steps).validate()
        assertTrue(steps.all { it.start.y < it.end.y })
    }

    @Test
    fun `changing action type preserves execution settings and creates appropriate coordinates`() {
        val screen = GestureScreen(1200, 2664, 0)
        val tap = GestureStep(GestureAction.TAP, ScreenPoint(400, 2600), repeatCount = 3, waitBefore = 750, enabled = false)
        val swipe = screen.changeAction(tap, GestureAction.SWIPE, 0)
        assertEquals(tap.start, swipe.start)
        assertTrue(swipe.end.y < swipe.start.y)
        assertTrue(swipe.followGlobalSwipeDuration)

        val doubleTap = screen.changeAction(swipe, GestureAction.DOUBLE_TAP, 0)
        assertEquals(tap.start, doubleTap.start)
        assertEquals(tap.start, doubleTap.end)
        assertEquals(GestureAction.DOUBLE_TAP.defaultDuration, doubleTap.duration)
        assertTrue(!doubleTap.followGlobalSwipeDuration)

        val back = screen.changeAction(swipe, GestureAction.BACK, 0)
        val hold = screen.changeAction(back, GestureAction.LONG_PRESS, 0)
        assertEquals(screen.newStep(GestureAction.LONG_PRESS, 0).start, hold.start)
        val steps = listOf(swipe, doubleTap, back, hold)
        assertTrue(steps.all { it.repeatCount == 3 && it.waitBefore == 750 && !it.enabled })
        GestureScript(screen = screen, steps = steps).validate()
    }

    @Test
    fun `touch recording converts taps holds and swipes to editable steps`() {
        val start = ScreenPoint(35, 70)
        val nearby = ScreenPoint(37, 72)
        val end = ScreenPoint(200, 350)
        val tap = GestureTouchCapture(start, 1_000, touchSlop = 8, longPressTimeout = 500)
        assertEquals(GestureStep(GestureAction.TAP, start), tap.finish(nearby, 1_120))

        val hold = GestureTouchCapture(start, 2_000, touchSlop = 8, longPressTimeout = 500)
        assertEquals(GestureStep(GestureAction.LONG_PRESS, start, duration = 580), hold.finish(nearby, 2_500))

        val swipe = GestureTouchCapture(start, 3_000, touchSlop = 8, longPressTimeout = 500)
        swipe.move(ScreenPoint(100, 150))
        assertEquals(GestureStep(GestureAction.SWIPE, start, end, duration = 650), swipe.finish(end, 3_650))
        assertEquals(null, swipe.finish(start, 3_650))
    }

    @Test
    fun `an invalid duration prevents playback or save`() {
        val screen = GestureScreen(1200, 2664, 0)
        val step = screen.newStep(GestureAction.DOUBLE_TAP, 0).copy(duration = 301)
        assertThrows(IllegalArgumentException::class.java) { GestureScript(screen = screen, steps = listOf(step)).validate() }
    }

    @Test
    fun `individual actions validate repeat counts and waits`() {
        val screen = GestureScreen(1200, 2664, 0)
        val step = GestureStep(GestureAction.HOME, repeatCount = 3, waitBefore = 250)
        val script = GestureScript(screen = screen, steps = listOf(step))
        script.validate()
        assertThrows(IllegalArgumentException::class.java) { script.copy(steps = listOf(step.copy(repeatCount = 0))).validate() }
        assertThrows(IllegalArgumentException::class.java) { script.copy(steps = listOf(step.copy(waitBefore = -1))).validate() }
    }

    @Test
    fun `existing swipe duration stays fixed while new swipes follow settings`() {
        val screen = GestureScreen(1200, 2664, 0)
        val default = screen.newStep(GestureAction.SWIPE, 0)
        val fixed = default.copy(duration = 920, followGlobalSwipeDuration = false)
        val settings = GestureSettings(swipeDuration = 1200)
        assertEquals(1200, default.forPlayback(settings, screen, 2f).duration)
        assertEquals(fixed, fixed.forPlayback(settings, screen, 2f))
    }

    @Test
    fun `offset stays within the configured radius and the screen for a double click`() {
        val screen = GestureScreen(1200, 2664, 0)
        val settings = GestureSettings(randomOffset = true, offsetDp = 3)
        val step = GestureStep(GestureAction.DOUBLE_TAP, ScreenPoint(0, 0))
        val random = Random(81)
        val positions = List(100) { step.forPlayback(settings, screen, 2f, random) }
        assertTrue(positions.any { it.start != step.start })
        assertTrue(positions.all {
            it.start == it.end && screen.contains(it.start) && it.start.x * it.start.x + it.start.y * it.start.y <= 36
        })
        assertEquals(step, step.forPlayback(settings.copy(randomOffset = false), screen, 2f))
    }

    @Test
    fun `script loop requires at least one execution and accepts zero interval`() {
        val screen = GestureScreen(1200, 2664, 0)
        val script = GestureScript(screen = screen, steps = listOf(screen.newStep(GestureAction.TAP, 0)))
        script.copy(repeatCount = 3, waitBefore = 0).validate()
        script.copy(repeatCount = 99_999).validate()
        assertThrows(IllegalArgumentException::class.java) { script.copy(repeatCount = 100_000).validate() }
        assertThrows(IllegalArgumentException::class.java) { script.copy(repeatCount = 0).validate() }
    }

    @Test
    fun `list and action waits apply before each execution including the first`() = runBlocking {
        val steps = listOf(GestureStep(GestureAction.HOME, repeatCount = 2, waitBefore = 20), GestureStep(GestureAction.BACK))
        val script = GestureScript(screen = GestureScreen(1200, 2664, 0), steps = steps, repeatCount = 2, waitBefore = 30)
        val events = mutableListOf<String>()
        var roundStart: TimeMark? = null
        var stepStart: TimeMark? = null
        withTimeout(5_000) {
            GestureRunControl().replay(
                script,
                perform = { step ->
                    if (step.action == GestureAction.HOME) assertTrue(checkNotNull(stepStart).elapsedNow().inWholeMilliseconds >= 15)
                    events += step.action.name
                },
                onStepStart = { _, index, repetition ->
                    if (index == 0 && repetition == 1) {
                        assertTrue(checkNotNull(roundStart).elapsedNow().inWholeMilliseconds >= 25)
                    }
                    stepStart = TimeSource.Monotonic.markNow()
                },
                onRoundWait = { round ->
                    events += "round $round"
                    roundStart = TimeSource.Monotonic.markNow()
                },
            )
        }
        assertEquals(listOf("round 1", "HOME", "HOME", "BACK", "round 2", "HOME", "HOME", "BACK"), events)
    }

    @Test
    fun `disabled actions skip repetitions and waits in every round`() = runBlocking {
        val script = GestureScript(
            screen = GestureScreen(1200, 2664, 0),
            steps = listOf(
                GestureStep(GestureAction.HOME, repeatCount = 3, waitBefore = 60_000, enabled = false),
                GestureStep(GestureAction.WAIT, duration = 60_000, enabled = false),
                GestureStep(GestureAction.BACK),
            ),
            repeatCount = 2,
        )
        val started = mutableListOf<Int>()
        val executed = mutableListOf<GestureAction>()
        withTimeout(2_000) {
            GestureRunControl().replay(
                script,
                perform = { executed += it.action },
                onStepStart = { _, index, _ -> started += index },
            )
        }
        assertEquals(listOf(2, 2), started)
        assertEquals(listOf(GestureAction.BACK, GestureAction.BACK), executed)
    }

    @Test
    fun `stopping between rounds terminates the whole run`() {
        val screen = GestureScreen(1200, 2664, 0)
        val script = GestureScript(
            screen = screen,
            steps = listOf(screen.newStep(GestureAction.TAP, 0)),
            repeatCount = 99_999,
            waitBefore = 1_000,
            waitBeforeFirstRound = false,
        )
        val actions = mutableListOf<GestureAction>()
        val control = GestureRunControl()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                control.replay(script, perform = { actions += it.action }, onRoundWait = { control.stop() })
            }
        }
        control.togglePause()
        assertEquals(GestureRunState.STOPPED, control.state)
        assertEquals(listOf(GestureAction.TAP), actions)
    }

    @Test
    fun `short pause and resume continue at the next repetition`() = runBlocking {
        val screen = GestureScreen(1200, 2664, 0)
        val script = GestureScript(
            screen = screen,
            steps = listOf(GestureStep(GestureAction.HOME, repeatCount = 2), GestureStep(GestureAction.BACK)),
        )
        val actions = mutableListOf<GestureAction>()
        val first = CompletableDeferred<Unit>()
        val control = GestureRunControl()
        withTimeout(2_000) {
            val playback = launch {
                control.replay(script, perform = { step ->
                    actions += step.action
                    if (actions.size == 1) {
                        control.togglePause()
                        first.complete(Unit)
                    }
                })
            }
            first.await()
            yield()
            assertEquals(listOf(GestureAction.HOME), actions)
            control.togglePause()
            playback.join()
            assertEquals(listOf(GestureAction.HOME, GestureAction.HOME, GestureAction.BACK), actions)
        }
    }
}
