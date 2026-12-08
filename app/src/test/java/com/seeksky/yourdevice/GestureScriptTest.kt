package com.seeksky.yourdevice

import com.seeksky.yourdevice.gestures.GestureAction
import com.seeksky.yourdevice.gestures.GestureRunControl
import com.seeksky.yourdevice.gestures.GestureRunState
import com.seeksky.yourdevice.gestures.GestureScreen
import com.seeksky.yourdevice.gestures.GestureScript
import com.seeksky.yourdevice.gestures.GestureSettings
import com.seeksky.yourdevice.gestures.GestureStep
import com.seeksky.yourdevice.gestures.ScreenPoint
import com.seeksky.yourdevice.gestures.delayAfter
import com.seeksky.yourdevice.gestures.forPlayback
import kotlin.random.Random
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
    fun `an invalid duration prevents playback or save`() {
        val screen = GestureScreen(1200, 2664, 0)
        val step = screen.newStep(GestureAction.DOUBLE_TAP, 0).copy(duration = 301)
        assertThrows(IllegalArgumentException::class.java) { GestureScript(screen = screen, steps = listOf(step)).validate() }
    }

    @Test
    fun `explicit waits replace the adjacent default delay without adding a trailing delay`() {
        val steps = listOf(GestureAction.TAP, GestureAction.WAIT, GestureAction.WAIT, GestureAction.SWIPE, GestureAction.BACK)
            .map { GestureStep(it) }
        assertEquals(listOf(0L, 0L, 0L, 300L, 0L), steps.indices.map { steps.delayAfter(it, 300) })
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
        script.copy(repeatCount = 3, repeatInterval = 0).validate()
        script.copy(repeatCount = 99_999).validate()
        assertThrows(IllegalArgumentException::class.java) { script.copy(repeatCount = 100_000).validate() }
        assertThrows(IllegalArgumentException::class.java) { script.copy(repeatCount = 0).validate() }
    }

    @Test
    fun `stopping between rounds terminates the whole run`() {
        val screen = GestureScreen(1200, 2664, 0)
        val script = GestureScript(screen = screen, steps = listOf(screen.newStep(GestureAction.TAP, 0)), repeatCount = 99_999)
        val executedRounds = mutableListOf<Int>()
        val control = GestureRunControl()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                control.replay(script, 0, { round, _, _ -> executedRounds += round }, onRoundWait = { control.stop() })
            }
        }
        control.togglePause()
        assertEquals(GestureRunState.STOPPED, control.state)
        assertEquals(listOf(1), executedRounds)
    }

    @Test
    fun `short pause and resume continue at the next action`() = runBlocking {
        val screen = GestureScreen(1200, 2664, 0)
        val script = GestureScript(screen = screen, steps = listOf(GestureStep(GestureAction.HOME), GestureStep(GestureAction.BACK)))
        val actions = mutableListOf<GestureAction>()
        val first = CompletableDeferred<Unit>()
        val control = GestureRunControl()
        withTimeout(2_000) {
            val playback = launch {
                control.replay(script, 0, { _, index, step ->
                    actions += step.action
                    if (index == 0) {
                        control.togglePause()
                        first.complete(Unit)
                    }
                }, onRoundWait = {})
            }
            first.await()
            yield()
            assertEquals(listOf(GestureAction.HOME), actions)
            control.togglePause()
            playback.join()
            assertEquals(listOf(GestureAction.HOME, GestureAction.BACK), actions)
        }
    }
}
