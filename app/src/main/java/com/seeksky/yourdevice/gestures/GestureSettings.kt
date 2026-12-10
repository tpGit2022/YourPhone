package com.seeksky.yourdevice.gestures

import android.content.Context
import androidx.core.content.edit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

private const val DEFAULT_ACTION_WAIT_BEFORE = 300

internal data class GestureSettings(
    val toolbarOpacity: Int = 70,
    val randomOffset: Boolean = false,
    val offsetDp: Int = 3,
    val swipeDuration: Int = 350,
    val defaultActionRepeatCount: Int = 1,
    val defaultActionWaitBefore: Int = DEFAULT_ACTION_WAIT_BEFORE,
    val defaultListRepeatCount: Int = 1,
    val defaultListWaitBefore: Int = 0,
) {
    companion object {
        val OPACITY_RANGE = 20..100
        val OFFSET_RANGE = 1..12
    }
}

internal class GestureSettingsStore(context: Context) {
    val preferences = context.getSharedPreferences("gesture_settings", Context.MODE_PRIVATE)
    val legacyActionInterval: Int
        get() = preferences.getInt("action_interval", DEFAULT_ACTION_WAIT_BEFORE).coerceIn(0, 60_000)

    fun read(): GestureSettings = GestureSettings(
        toolbarOpacity = preferences.getInt("toolbar_opacity", 70).coerceIn(GestureSettings.OPACITY_RANGE),
        randomOffset = preferences.getBoolean("random_offset", false),
        offsetDp = preferences.getInt("offset_dp", 3).coerceIn(GestureSettings.OFFSET_RANGE),
        swipeDuration = preferences.getInt("swipe_duration", 350).coerceIn(GestureAction.SWIPE.durationRange),
        defaultActionRepeatCount = preferences.getInt("default_action_repeat_count", 1).coerceIn(EXECUTION_COUNT_RANGE),
        defaultActionWaitBefore = preferences.getInt("default_action_wait_before", legacyActionInterval).coerceIn(EXECUTION_WAIT_RANGE),
        defaultListRepeatCount = preferences.getInt("default_list_repeat_count", 1).coerceIn(EXECUTION_COUNT_RANGE),
        defaultListWaitBefore = preferences.getInt("default_list_wait_before", 0).coerceIn(EXECUTION_WAIT_RANGE),
    )

    fun save(settings: GestureSettings) = preferences.edit {
        putInt("toolbar_opacity", settings.toolbarOpacity)
        putBoolean("random_offset", settings.randomOffset)
        putInt("offset_dp", settings.offsetDp)
        putInt("swipe_duration", settings.swipeDuration)
        putInt("default_action_repeat_count", settings.defaultActionRepeatCount)
        putInt("default_action_wait_before", settings.defaultActionWaitBefore)
        putInt("default_list_repeat_count", settings.defaultListRepeatCount)
        putInt("default_list_wait_before", settings.defaultListWaitBefore)
    }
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
