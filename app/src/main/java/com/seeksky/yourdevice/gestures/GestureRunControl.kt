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
        actionInterval: Int,
        onStep: suspend (round: Int, index: Int, step: GestureStep) -> Unit,
        onRoundWait: (round: Int) -> Unit,
    ) {
        for (round in 1..script.repeatCount) {
            for ((index, step) in script.steps.withIndex()) {
                awaitRunning()
                onStep(round, index, step)
                if (step.action == GestureAction.WAIT) waitFor(step.duration.toLong())
                waitFor(script.steps.delayAfter(index, actionInterval))
            }
            awaitRunning()
            if (round < script.repeatCount && script.repeatInterval > 0) {
                onRoundWait(round)
                waitFor(script.repeatInterval.toLong())
            }
        }
    }
}
