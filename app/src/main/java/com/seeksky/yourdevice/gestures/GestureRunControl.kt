package com.seeksky.yourdevice.gestures

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

internal enum class GestureRunState { RUNNING, PAUSED, STOPPED }

/** A single playback session, including all of its repetitions and waits. */
internal class GestureRunControl {
    private val mode = MutableStateFlow(GestureRunState.RUNNING)
    val state: GestureRunState get() = mode.value

    fun togglePause() {
        when (state) {
            GestureRunState.RUNNING -> mode.value = GestureRunState.PAUSED
            GestureRunState.PAUSED -> mode.value = GestureRunState.RUNNING
            GestureRunState.STOPPED -> Unit
        }
    }

    fun stop(): Boolean {
        if (state == GestureRunState.STOPPED) return false
        mode.value = GestureRunState.STOPPED
        return true
    }

    suspend fun awaitRunning() {
        currentCoroutineContext().ensureActive()
        if (mode.first { it != GestureRunState.PAUSED } == GestureRunState.STOPPED) {
            throw CancellationException("回放已停止")
        }
    }

    private suspend fun waitFor(millis: Long) {
        var remaining = millis
        while (remaining > 0) {
            awaitRunning()
            val start = TimeSource.Monotonic.markNow()
            val interrupted = withTimeoutOrNull(remaining) { mode.first { it != GestureRunState.RUNNING } }
            if (interrupted == null) return
            remaining -= start.elapsedNow().inWholeMilliseconds
        }
    }

    suspend fun replay(
        script: GestureScript,
        perform: suspend (GestureStep) -> Unit,
        onStepStart: (round: Int, index: Int, repetition: Int) -> Unit = { _, _, _ -> },
        onRoundWait: (round: Int) -> Unit = {},
    ) {
        for (round in 1..script.repeatCount) {
            awaitRunning()
            if (script.waitBefore > 0 && (round > 1 || script.waitBeforeFirstRound)) {
                onRoundWait(round)
                waitFor(script.waitBefore.toLong())
            }
            for ((index, step) in script.steps.withIndex()) {
                if (!step.enabled) continue
                for (repetition in 1..step.repeatCount) {
                    awaitRunning()
                    onStepStart(round, index, repetition)
                    waitFor(step.waitBefore.toLong())
                    awaitRunning()
                    if (step.action == GestureAction.WAIT) waitFor(step.duration.toLong()) else perform(step)
                }
            }
        }
    }
}
