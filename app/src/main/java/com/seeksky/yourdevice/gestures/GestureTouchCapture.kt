package com.seeksky.yourdevice.gestures

internal class GestureTouchCapture(
    private val start: ScreenPoint,
    private val startedAt: Long,
    private val touchSlop: Int,
    private val longPressTimeout: Int,
) {
    private var dragged = false

    fun move(point: ScreenPoint) {
        if (outsideTouchSlop(point)) dragged = true
    }

    fun finish(end: ScreenPoint, endedAt: Long): GestureStep? {
        val elapsed = (endedAt - startedAt).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val action = when {
            outsideTouchSlop(end) -> GestureAction.SWIPE
            dragged -> return null
            elapsed >= longPressTimeout -> GestureAction.LONG_PRESS
            else -> GestureAction.TAP
        }
        val duration = if (action == GestureAction.LONG_PRESS) maxOf(elapsed, longPressTimeout + 80) else elapsed
        return GestureStep(
            action = action,
            start = start,
            end = if (action == GestureAction.SWIPE) end else start,
            duration = duration.coerceIn(action.durationRange),
        )
    }

    private fun outsideTouchSlop(point: ScreenPoint): Boolean {
        val dx = point.x.toLong() - start.x
        val dy = point.y.toLong() - start.y
        return dx * dx + dy * dy > touchSlop.toLong() * touchSlop
    }
}
