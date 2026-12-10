package com.seeksky.yourdevice.gestures

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import android.view.WindowManager
import java.io.File
import java.io.OutputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal val EXECUTION_COUNT_RANGE = 1..99_999
internal val EXECUTION_WAIT_RANGE = 0..3_600_000

internal data class ScreenPoint(val x: Int, val y: Int)

internal data class GestureScreen(val width: Int, val height: Int, val rotation: Int) {
    fun contains(point: ScreenPoint) = point.x in 0 until width && point.y in 0 until height

    fun newStep(action: GestureAction, index: Int): GestureStep {
        val slot = index % 5
        val start = ScreenPoint(width / 3 + slot * (width / 15), height / 3 + slot * (height / 15))
        val end = if (action == GestureAction.SWIPE) defaultSwipeEnd(start) else start
        return GestureStep(action, start, end, followGlobalSwipeDuration = action == GestureAction.SWIPE)
    }

    fun changeAction(step: GestureStep, action: GestureAction, index: Int): GestureStep {
        if (step.action == action) return step
        val defaults = newStep(action, index)
        val start = if (step.action.usesPoint && action.usesPoint) step.start else defaults.start
        val end = if (action == GestureAction.SWIPE) defaultSwipeEnd(start) else start
        return defaults.copy(
            start = start,
            end = end,
            repeatCount = step.repeatCount,
            waitBefore = step.waitBefore,
            enabled = step.enabled,
        )
    }

    private fun defaultSwipeEnd(start: ScreenPoint): ScreenPoint {
        val distance = (height / 6).coerceAtLeast(1)
        val y = if (start.y + distance < height) start.y + distance else (start.y - distance).coerceAtLeast(0)
        return start.copy(y = y)
    }
}

@Suppress("DEPRECATION")
internal fun WindowManager.gestureScreen(): GestureScreen {
    val size = if (Build.VERSION.SDK_INT >= 30) {
        currentWindowMetrics.bounds.let { android.graphics.Point(it.width(), it.height()) }
    } else {
        android.graphics.Point().also(defaultDisplay::getRealSize)
    }
    return GestureScreen(size.x, size.y, defaultDisplay.rotation)
}

internal enum class GestureAction(
    val title: String,
    val inputCode: Int,
    val defaultDuration: Int = 0,
    val parameter: String? = null,
) {
    TAP("点击", 1),
    DOUBLE_TAP("双击", 2, 90, "两次点击间隔"),
    LONG_PRESS("长按", 3, 700, "按住时长"),
    SWIPE("滑动", 4, 350, "滑动时长"),
    HOME("主页", 5),
    BACK("返回", 6),
    WAIT("等待", 0, 600, "等待时间");

    val usesPoint: Boolean get() = inputCode in 1..4
    val durationRange: IntRange
        get() = when (this) {
            DOUBLE_TAP -> 40..300
            LONG_PRESS -> 500..60_000
            SWIPE, WAIT -> 1..60_000
            else -> 0..0
        }
}

internal data class GestureStep(
    val action: GestureAction,
    val start: ScreenPoint = ScreenPoint(0, 0),
    val end: ScreenPoint = start,
    val duration: Int = action.defaultDuration,
    val followGlobalSwipeDuration: Boolean = false,
    val repeatCount: Int = 1,
    val waitBefore: Int = 0,
    val enabled: Boolean = true,
)

internal data class GestureScript(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val screen: GestureScreen,
    val steps: List<GestureStep> = emptyList(),
    val repeatCount: Int = 1,
    val waitBefore: Int = 0,
    // Older scripts stored an interval between rounds and started the first round immediately.
    val waitBeforeFirstRound: Boolean = true,
) {
    val displayName: String get() = title.ifBlank { "未命名" } + ".脚本"

    fun validate() {
        require(steps.isNotEmpty()) { "请先添加动作" }
        require(repeatCount in EXECUTION_COUNT_RANGE && waitBefore in EXECUTION_WAIT_RANGE) { "动作列表的执行次数或等待时间超出范围" }
        require(steps.all { it.repeatCount in EXECUTION_COUNT_RANGE && it.waitBefore in EXECUTION_WAIT_RANGE }) {
            "有动作的执行次数或等待时间超出范围"
        }
        require(steps.all { step ->
            step.duration in step.action.durationRange && (!step.action.usesPoint || screen.contains(step.start)) &&
                (step.action != GestureAction.SWIPE || screen.contains(step.end)) &&
                (!step.followGlobalSwipeDuration || step.action == GestureAction.SWIPE)
        }) { "有动作的坐标或时长超出范围" }
    }
}

internal class GestureScriptStore(context: Context) {
    private val folder = File(context.filesDir, "gesture-scripts")
    private val settingsStore = GestureSettingsStore(context)

    fun list(): List<GestureScript> = folder.listFiles { file -> file.name.endsWith(".脚本") }.orEmpty()
        .sortedByDescending { it.lastModified() }
        .mapNotNull { file -> runCatching { read(file.nameWithoutExtension) }.getOrNull() }

    fun read(id: String): GestureScript {
        val json = JSONObject(AtomicFile(scriptFile(id)).readFully().decodeToString())
        require(json.getInt("format") == 1) { "无法读取此版本的脚本" }
        val screen = GestureScreen(json.getInt("width"), json.getInt("height"), json.getInt("rotation"))
        val items = json.getJSONArray("steps")
        val legacyInterval = settingsStore.legacyActionInterval
        val steps = buildList<GestureStep> {
            for (index in 0 until items.length()) {
                val step = items.getJSONObject(index)
                val action = GestureAction.valueOf(step.getString("action"))
                val previous = lastOrNull()?.action
                val legacyWait = if (previous == null || previous == GestureAction.WAIT || action == GestureAction.WAIT) 0 else legacyInterval
                add(GestureStep(
                    action = action,
                    start = ScreenPoint(step.getInt("x"), step.getInt("y")),
                    end = ScreenPoint(step.getInt("endX"), step.getInt("endY")),
                    duration = step.getInt("duration"),
                    followGlobalSwipeDuration = step.optBoolean("followGlobalSwipeDuration", false),
                    repeatCount = step.optInt("repeatCount", 1),
                    waitBefore = step.optInt("waitBefore", legacyWait),
                    enabled = step.optBoolean("enabled", true),
                ))
            }
        }
        return GestureScript(
            id, json.getString("title"), screen, steps,
            repeatCount = json.optInt("repeatCount", 1),
            waitBefore = json.optInt("waitBefore", json.optInt("repeatInterval", 1_000)),
            waitBeforeFirstRound = json.optBoolean("waitBeforeFirstRound", json.has("waitBefore")),
        ).also(GestureScript::validate)
    }

    fun save(script: GestureScript) {
        script.validate()
        require(script.title.isNotBlank() && script.title.length <= 80) { "请输入 1 到 80 个字符的脚本名称" }
        val steps = JSONArray()
        script.steps.forEach { step ->
            steps.put(JSONObject().put("action", step.action.name).put("duration", step.duration)
                .put("x", step.start.x).put("y", step.start.y).put("endX", step.end.x).put("endY", step.end.y)
                .put("followGlobalSwipeDuration", step.followGlobalSwipeDuration)
                .put("repeatCount", step.repeatCount).put("waitBefore", step.waitBefore)
                .put("enabled", step.enabled))
        }
        val json = JSONObject().put("format", 1).put("title", script.title).put("width", script.screen.width)
            .put("height", script.screen.height).put("rotation", script.screen.rotation).put("steps", steps)
            .put("repeatCount", script.repeatCount).put("waitBefore", script.waitBefore)
            .put("waitBeforeFirstRound", script.waitBeforeFirstRound)
        val file = AtomicFile(scriptFile(script.id))
        val output = file.startWrite()
        try {
            output.write(json.toString().encodeToByteArray())
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    fun delete(id: String) = AtomicFile(scriptFile(id)).delete()

    fun export(id: String, output: OutputStream) {
        AtomicFile(scriptFile(id)).openRead().use { it.copyTo(output) }
    }

    private fun scriptFile(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(folder, "$id.脚本")
    }
}
