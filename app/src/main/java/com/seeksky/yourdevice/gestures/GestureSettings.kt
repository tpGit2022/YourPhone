package com.seeksky.yourdevice.gestures

import android.content.Context
import androidx.core.content.edit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

internal data class GestureSettings(
    val toolbarOpacity: Int = 70,
    val randomOffset: Boolean = false,
    val offsetDp: Int = 3,
    val swipeDuration: Int = 350,
    val actionInterval: Int = 300,
) {
    companion object {
        val OPACITY_RANGE = 20..100
        val OFFSET_RANGE = 1..12
        val INTERVAL_RANGE = 0..60_000
    }
}

internal class GestureSettingsStore(context: Context) {
    val preferences = context.getSharedPreferences("gesture_settings", Context.MODE_PRIVATE)

    fun read(): GestureSettings = GestureSettings(
        toolbarOpacity = preferences.getInt("toolbar_opacity", 70).coerceIn(GestureSettings.OPACITY_RANGE),
        randomOffset = preferences.getBoolean("random_offset", false),
        offsetDp = preferences.getInt("offset_dp", 3).coerceIn(GestureSettings.OFFSET_RANGE),
        swipeDuration = preferences.getInt("swipe_duration", 350).coerceIn(GestureAction.SWIPE.durationRange),
        actionInterval = preferences.getInt("action_interval", 300).coerceIn(GestureSettings.INTERVAL_RANGE),
    )

    fun save(settings: GestureSettings) = preferences.edit {
        putInt("toolbar_opacity", settings.toolbarOpacity)
        putBoolean("random_offset", settings.randomOffset)
        putInt("offset_dp", settings.offsetDp)
        putInt("swipe_duration", settings.swipeDuration)
        putInt("action_interval", settings.actionInterval)
    }
}

internal fun List<GestureStep>.delayAfter(index: Int, defaultMillis: Int): Long {
    val next = getOrNull(index + 1) ?: return 0L
    return if (this[index].action == GestureAction.WAIT || next.action == GestureAction.WAIT) 0L else defaultMillis.toLong()
}

internal fun GestureStep.forPlayback(
    settings: GestureSettings,
    screen: GestureScreen,
    density: Float,
    random: Random = Random.Default,
): GestureStep = when (action) {
    GestureAction.SWIPE -> if (followGlobalSwipeDuration) copy(duration = settings.swipeDuration) else this
    GestureAction.TAP, GestureAction.DOUBLE_TAP, GestureAction.LONG_PRESS -> {
        if (!settings.randomOffset) this else {
            val radius = (settings.offsetDp * density).roundToInt() * sqrt(random.nextDouble())
            val angle = random.nextDouble() * 2 * PI
            val point = ScreenPoint(
                (start.x + (radius * cos(angle)).toInt()).coerceIn(0, screen.width - 1),
                (start.y + (radius * sin(angle)).toInt()).coerceIn(0, screen.height - 1),
            )
            copy(start = point, end = point)
        }
    }
    else -> this
}
