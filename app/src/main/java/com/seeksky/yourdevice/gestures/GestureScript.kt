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

internal data class ScreenPoint(val x: Int, val y: Int)

internal data class GestureScreen(val width: Int, val height: Int, val rotation: Int) {
    fun contains(point: ScreenPoint) = point.x in 0 until width && point.y in 0 until height

    fun newStep(action: GestureAction, index: Int): GestureStep {
        val slot = index % 5
        val start = ScreenPoint(width / 3 + slot * (width / 15), height / 3 + slot * (height / 15))
        val end = if (action == GestureAction.SWIPE) start.copy(y = start.y + height / 6) else start
        return GestureStep(action, start, end, followGlobalSwipeDuration = action == GestureAction.SWIPE)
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
)

internal data class GestureScript(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val screen: GestureScreen,
    val steps: List<GestureStep> = emptyList(),
    val repeatCount: Int = 1,
    val repeatInterval: Int = 1_000,
) {
    val displayName: String get() = title.ifBlank { "未命名" } + ".脚本"

    fun validate() {
        require(steps.isNotEmpty()) { "请先添加动作" }
        require(repeatCount in REPEAT_COUNT_RANGE && repeatInterval in REPEAT_INTERVAL_RANGE) { "循环次数或间隔超出范围" }
        require(steps.all { step ->
            step.duration in step.action.durationRange && (!step.action.usesPoint || screen.contains(step.start)) &&
                (step.action != GestureAction.SWIPE || screen.contains(step.end)) &&
                (!step.followGlobalSwipeDuration || step.action == GestureAction.SWIPE)
        }) { "有动作的坐标或时长超出范围" }
    }

    companion object {
        val REPEAT_COUNT_RANGE = 1..99_999
        val REPEAT_INTERVAL_RANGE = 0..3_600_000
    }
}

internal class GestureScriptStore(context: Context) {
    private val folder = File(context.filesDir, "gesture-scripts")

    fun list(): List<GestureScript> = folder.listFiles { file -> file.name.endsWith(".脚本") }.orEmpty()
        .sortedByDescending { it.lastModified() }
        .mapNotNull { file -> runCatching { read(file.nameWithoutExtension) }.getOrNull() }

    fun read(id: String): GestureScript {
        val json = JSONObject(AtomicFile(scriptFile(id)).readFully().decodeToString())
        require(json.getInt("format") == 1) { "无法读取此版本的脚本" }
        val screen = GestureScreen(json.getInt("width"), json.getInt("height"), json.getInt("rotation"))
        val items = json.getJSONArray("steps")
        val steps = List(items.length()) { index ->
            val step = items.getJSONObject(index)
            GestureStep(
                GestureAction.valueOf(step.getString("action")),
                ScreenPoint(step.getInt("x"), step.getInt("y")),
                ScreenPoint(step.getInt("endX"), step.getInt("endY")),
                step.getInt("duration"),
                step.optBoolean("followGlobalSwipeDuration", false),
            )
        }
        return GestureScript(
            id, json.getString("title"), screen, steps,
            repeatCount = json.optInt("repeatCount", 1),
            repeatInterval = json.optInt("repeatInterval", 1_000),
        ).also(GestureScript::validate)
    }

    fun save(script: GestureScript) {
        script.validate()
        require(script.title.isNotBlank() && script.title.length <= 80) { "请输入 1 到 80 个字符的脚本名称" }
        val steps = JSONArray()
        script.steps.forEach { step ->
            steps.put(JSONObject().put("action", step.action.name).put("duration", step.duration)
                .put("x", step.start.x).put("y", step.start.y).put("endX", step.end.x).put("endY", step.end.y)
                .put("followGlobalSwipeDuration", step.followGlobalSwipeDuration))
        }
        val json = JSONObject().put("format", 1).put("title", script.title).put("width", script.screen.width)
            .put("height", script.screen.height).put("rotation", script.screen.rotation).put("steps", steps)
            .put("repeatCount", script.repeatCount).put("repeatInterval", script.repeatInterval)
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
