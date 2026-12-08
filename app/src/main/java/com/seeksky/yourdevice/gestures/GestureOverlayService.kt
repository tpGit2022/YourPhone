package com.seeksky.yourdevice.gestures

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.InputType
import android.view.Display
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import rikka.shizuku.Shizuku

internal data class GestureSession(val active: Boolean = false, val runId: String? = null, val message: String = "") {
    val playing: Boolean get() = runId != null
}

private class ActiveGestureRun(context: Context) {
    val id = UUID.randomUUID().toString()
    val runner = GesturePlayback(context)
    val control = GestureRunControl()
    var job: Job? = null
    var stopMessage: String? = null
    var progress = "正在准备回放"
}

class GestureOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windows: GestureEditorWindows
    private lateinit var store: GestureScriptStore
    private lateinit var settingsStore: GestureSettingsStore
    private var script: GestureScript? = null
    private var dirty = false
    private var saving = false
    private var showMarks = true
    private var activeRun: ActiveGestureRun? = null
    private var opening = false
    private val settingsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        windows.setToolbarOpacity(settingsStore.read().toolbarOpacity)
    }
    private val binderDead = Shizuku.OnBinderDeadListener {
        scope.launch { activeRun?.let { stopPlayback(it.id, "Shizuku 已断开，回放已停止") } }
    }

    override fun onCreate() {
        super.onCreate()
        val windowContext = if (Build.VERSION.SDK_INT >= 30) {
            val display = checkNotNull(getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY))
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else this
        windows = GestureEditorWindows(windowContext)
        store = GestureScriptStore(this)
        settingsStore = GestureSettingsStore(this)
        windows.setToolbarOpacity(settingsStore.read().toolbarOpacity)
        settingsStore.preferences.registerOnSharedPreferenceChangeListener(settingsChanged)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "手势脚本", NotificationManager.IMPORTANCE_LOW),
        )
        Shizuku.addBinderDeadListener(binderDead)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            EDIT -> {
                if (script != null || opening) return START_NOT_STICKY
                if (!Settings.canDrawOverlays(this)) {
                    finishSession("请先允许悬浮窗")
                    return START_NOT_STICKY
                }
                opening = true
                publish("正在打开手势编辑器")
                scope.launch {
                    try {
                        val id = intent.getStringExtra(SCRIPT_ID)
                        script = if (id == null) GestureScript(screen = windows.screen()) else withContext(Dispatchers.IO) { store.read(id) }
                        showMarks = !intent.getBooleanExtra(PREVIEW, false)
                        val hint = if (showMarks) "切到目标页面，再添加或摆放动作" else "切到脚本的起始页面，然后点「运行」"
                        renderEditor(hint)
                        showMessage(hint)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        finishSession(failure.message ?: "无法打开悬浮工具栏")
                    } finally {
                        opening = false
                    }
                }
            }
            STOP -> {
                intent.getStringExtra(RUN_ID)?.let { stopPlayback(it) }
                if (script == null && !opening) stopSelf()
            }
            CLOSE -> if (script != null) requestClose() else if (!opening) stopSelf()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val current = script ?: return
        val matches = windows.screen() == current.screen
        val run = activeRun
        if (run != null) {
            if (!matches) stopPlayback(run.id, "屏幕方向或尺寸已变化，回放已停止")
        } else if (matches) {
            renderEditor()
        } else {
            renderEditor("屏幕方向或尺寸已变化，请恢复到编辑脚本时的屏幕配置")
        }
    }

    private fun renderEditor(message: String = "悬浮工具栏已开启") {
        val current = script ?: return
        if (!Settings.canDrawOverlays(this)) {
            finishSession("悬浮窗权限已关闭")
            return
        }
        windows.closePanel()
        windows.toolbar(listOf(
            "添加动作" to ::addAction,
            "动作列表" to ::showActions,
            (if (showMarks) "隐藏标记" else "显示标记") to {
                showMarks = !showMarks
                renderEditor()
            },
            "保存" to { saveScript() },
            "运行" to ::runScript,
            "关闭" to ::requestClose,
        ))
        if (showMarks && current.screen == windows.screen()) {
            windows.marks(current.steps, onMove = { index, end, point ->
                val step = script?.steps?.getOrNull(index) ?: return@marks
                replaceStep(index, if (end) step.copy(end = point) else step.copy(start = point))
            }, onEdit = ::editAction)
        } else {
            windows.clearMarks()
        }
        publish(message)
    }

    private fun addAction() {
        val current = script ?: return
        if (windows.screen() != current.screen) {
            showMessage("请先恢复到编辑脚本时的屏幕方向和尺寸")
            return
        }
        windows.showPanel("添加动作") {
            GestureAction.entries.forEach { action ->
                addView(windows.button(action.title) {
                    val active = checkNotNull(script)
                    val step = active.screen.newStep(action, active.steps.size)
                    val initial = if (action == GestureAction.LONG_PRESS) {
                        val timeout = ViewConfiguration.getLongPressTimeout() + 80
                        step.copy(duration = maxOf(step.duration, timeout).coerceIn(action.durationRange))
                    } else step
                    updateSteps(active.steps + initial)
                    showMarks = true
                    renderEditor()
                })
            }
            addView(windows.button("取消", onClick = windows::closePanel))
        }
    }

    private fun showActions() {
        val current = script ?: return
        windows.showPanel("动作列表") {
            addView(windows.button("循环设置 · ${current.repeatCount} 次", onClick = ::editLoop))
            if (current.steps.isEmpty()) addView(windows.label("还没有动作"))
            current.steps.forEachIndexed { index, step ->
                val row = windows.row()
                val details = when {
                    step.followGlobalSwipeDuration -> " · 跟随全局"
                    step.duration > 0 -> " · ${step.duration} ms"
                    else -> ""
                }
                val title = "${index + 1}. ${step.action.title}$details"
                row.addView(windows.button(title) { editAction(index) }, LinearLayout.LayoutParams(0, -2, 1f))
                if (index > 0) row.addView(windows.button("上移") { moveStep(index, index - 1) })
                if (index < current.steps.lastIndex) row.addView(windows.button("下移") { moveStep(index, index + 1) })
                addView(row)
            }
            addView(windows.button("完成") { renderEditor() })
        }
    }

    private fun editAction(index: Int) {
        val step = script?.steps?.getOrNull(index) ?: return
        val parameter = step.action.parameter
        windows.showPanel("${index + 1}. ${step.action.title}", focusable = parameter != null) {
            if (step.action.usesPoint) {
                val coordinates = "落点 (${step.start.x}, ${step.start.y})" +
                    if (step.action == GestureAction.SWIPE) " → (${step.end.x}, ${step.end.y})" else ""
                addView(windows.label(coordinates))
            }
            val globalDuration = if (step.action == GestureAction.SWIPE) {
                val millis = settingsStore.read().swipeDuration
                windows.checkBox("跟随全局滑动时长（$millis 毫秒）", step.followGlobalSwipeDuration).also(::addView)
            } else null
            val input = parameter?.let {
                addView(windows.label("$it（毫秒）"))
                val displayedDuration = if (step.followGlobalSwipeDuration) settingsStore.read().swipeDuration else step.duration
                windows.edit(displayedDuration.toString(), it).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    isEnabled = globalDuration?.isChecked != true
                    addView(this)
                }
            }
            globalDuration?.setOnCheckedChangeListener { _, checked -> input?.isEnabled = !checked }
            addView(windows.button("删除此动作") {
                val current = checkNotNull(script)
                updateSteps(current.steps.toMutableList().apply { removeAt(index) })
                renderEditor()
                showActions()
            })
            addView(windows.button("完成", primary = true) {
                val follows = globalDuration?.isChecked == true
                val duration = if (input == null || follows) step.duration else input.text.toString().toIntOrNull()
                if (duration == null || duration !in step.action.durationRange) {
                    input?.error = "请输入 ${step.action.durationRange.first}–${step.action.durationRange.last} 毫秒"
                    return@button
                }
                replaceStep(index, step.copy(duration = duration, followGlobalSwipeDuration = follows))
                renderEditor()
            })
            addView(windows.button("取消", onClick = windows::closePanel))
        }
    }

    private fun editLoop() {
        val current = script ?: return
        windows.showPanel("循环设置", focusable = true) {
            val range = GestureScript.REPEAT_COUNT_RANGE
            addView(windows.label("执行次数（${range.first}–${range.last} 次）"))
            val count = windows.edit(current.repeatCount.toString(), "执行次数").apply { inputType = InputType.TYPE_CLASS_NUMBER }
            addView(count)
            addView(windows.label("循环间隔（毫秒）"))
            val interval = windows.edit(current.repeatInterval.toString(), "循环间隔").apply { inputType = InputType.TYPE_CLASS_NUMBER }
            addView(interval)
            addView(windows.button("应用", primary = true) {
                val repetitions = count.text.toString().toIntOrNull()
                val millis = interval.text.toString().toIntOrNull()
                if (repetitions == null || repetitions !in range) {
                    count.error = "请输入 ${range.first} 到 ${range.last}"
                    return@button
                }
                if (millis == null || millis !in GestureScript.REPEAT_INTERVAL_RANGE) {
                    interval.error = "请输入 0 到 3600000 毫秒"
                    return@button
                }
                val previous = checkNotNull(script)
                val updated = previous.copy(repeatCount = repetitions, repeatInterval = millis)
                if (previous != updated) {
                    script = updated
                    dirty = true
                }
                showActions()
            })
            addView(windows.button("取消", onClick = ::showActions))
        }
    }

    private fun moveStep(from: Int, to: Int) {
        val current = script ?: return
        updateSteps(current.steps.toMutableList().apply { add(to, removeAt(from)) })
        renderEditor()
        showActions()
    }

    private fun replaceStep(index: Int, step: GestureStep) {
        val current = script ?: return
        if (current.steps[index] != step) updateSteps(current.steps.toMutableList().apply { set(index, step) })
    }

    private fun updateSteps(steps: List<GestureStep>) {
        script = script?.copy(steps = steps)
        dirty = true
    }

    private fun saveScript(close: Boolean = false) {
        val current = script ?: return
        if (current.steps.isEmpty()) {
            showMessage("请先添加动作")
            return
        }
        windows.showPanel("保存脚本", focusable = true) {
            val name = windows.edit(current.title, "脚本名称")
            addView(name)
            addView(windows.button("保存 .脚本", primary = true) {
                if (saving) return@button
                val title = name.text.toString().trim().removeSuffix(".脚本").trim()
                if (title.isBlank() || title.length > 80) {
                    name.error = "请输入 1 到 80 个字符的脚本名称"
                    return@button
                }
                saving = true
                val snapshot = checkNotNull(script).copy(title = title)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.save(snapshot) }
                        dirty = script?.copy(title = snapshot.title) != snapshot
                        script = script?.copy(title = snapshot.title)
                        revision.value++
                        if (close && !dirty) finishSession("已保存 ${snapshot.displayName}")
                        else {
                            renderEditor("已保存 ${snapshot.displayName}")
                            showMessage("已保存 ${snapshot.displayName}")
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        showMessage(failure.message ?: "保存脚本失败")
                    } finally {
                        saving = false
                    }
                }
            })
            addView(windows.button("取消", onClick = windows::closePanel))
        }
    }

    private fun requestClose() {
        if (saving || activeRun != null) return
        if (!dirty) {
            finishSession()
            return
        }
        windows.showPanel("关闭悬浮工具栏？") {
            addView(windows.button("保存并关闭", primary = true) { saveScript(close = true) })
            addView(windows.button("放弃本次修改") { finishSession() })
            addView(windows.button("继续编辑", onClick = windows::closePanel))
        }
    }

    private fun runScript() {
        val current = script ?: return
        if (saving || activeRun != null) return
        val problem = runCatching {
            current.validate()
            check(current.screen == windows.screen()) { "请先恢复到编辑脚本时的屏幕方向和尺寸" }
            check(canShowStopNotification(this)) { "请在模拟点击页允许通知，以便回放时停止" }
        }.exceptionOrNull()
        if (problem != null) {
            showMessage(problem.message.orEmpty())
            return
        }
        val run = ActiveGestureRun(this)
        val settings = settingsStore.read()
        val density = resources.displayMetrics.density
        activeRun = run
        // Enter the cleanup scope before Stop can cancel the first dispatch.
        run.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var outcome = "回放完成"
            try {
                windows.clear()
                windows.showPlaybackControl(onPause = { togglePause(run) }, onStop = { stopPlayback(run.id) })
                publishRun(run)
                yield()
                run.control.awaitRunning()
                run.runner.connect()
                delay(250)
                run.control.replay(
                    current, settings.actionInterval,
                    onStep = { round, index, step ->
                        check(current.screen == windows.screen()) { "屏幕方向或尺寸已变化，回放已停止" }
                        run.progress = "第 $round/${current.repeatCount} 轮 · ${index + 1}/${current.steps.size} · ${step.action.title}"
                        publishRun(run)
                        if (step.action != GestureAction.WAIT) {
                            val input = step.forPlayback(settings, current.screen, density)
                            if (input.action.usesPoint && windows.avoidPlaybackTouch(input.start)) {
                                delay(80)
                                run.control.awaitRunning()
                            }
                            run.runner.perform(input)
                        }
                    },
                    onRoundWait = { round ->
                        run.progress = "第 $round/${current.repeatCount} 轮已完成 · 等待下一轮"
                        publishRun(run)
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                outcome = failure.message ?: "回放失败"
            } finally {
                withContext(NonCancellable) {
                    run.runner.cancel()
                    run.runner.close()
                    if (activeRun === run) {
                        activeRun = null
                        if (script != null) {
                            val result = run.stopMessage ?: outcome
                            renderEditor(result)
                            showMessage(result)
                        }
                    }
                }
            }
        }
    }

    private fun togglePause(run: ActiveGestureRun) {
        if (activeRun !== run || run.control.state == GestureRunState.STOPPED) return
        run.control.togglePause()
        publishRun(run)
    }

    private fun stopPlayback(runId: String, message: String = "整份脚本已停止") {
        val run = activeRun ?: return
        if (run.id != runId || !run.control.stop()) return
        run.stopMessage = message
        run.job?.cancel()
        scope.launch { run.runner.cancel() }
        publishRun(run)
    }

    private fun publishRun(run: ActiveGestureRun) {
        val state = run.control.state
        windows.updatePlaybackControl(state)
        val message = when (state) {
            GestureRunState.RUNNING -> run.progress
            GestureRunState.PAUSED -> "已暂停 · ${run.progress}"
            GestureRunState.STOPPED -> "正在停止整份脚本…"
        }
        publish(message, run.id)
    }

    private fun publish(message: String, runId: String? = null) {
        mutableSession.value = GestureSession(active = true, runId = runId, message = message)
        val command = Intent(this, GestureOverlayService::class.java)
        if (runId != null) {
            command.setAction(STOP).setData("yourdevice://gesture/stop/$runId".toUri()).putExtra(RUN_ID, runId)
        } else {
            command.setAction(CLOSE)
        }
        val pending = PendingIntent.getService(this, 0, command, PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(script?.displayName ?: "YourDevice 手势脚本")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, if (runId != null) "停止" else "关闭工具栏", pending)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun finishSession(message: String = "") {
        script = null
        windows.clear()
        mutableSession.value = GestureSession(message = message)
        if (message.isNotBlank()) showMessage(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        Shizuku.removeBinderDeadListener(binderDead)
        settingsStore.preferences.unregisterOnSharedPreferenceChangeListener(settingsChanged)
        script = null
        val run = activeRun
        activeRun = null
        run?.control?.stop()
        run?.runner?.close()
        scope.cancel()
        windows.clear()
        if (mutableSession.value.active) mutableSession.value = GestureSession()
        super.onDestroy()
    }

    companion object {
        internal const val EDIT = "com.seeksky.yourdevice.gestures.EDIT"
        internal const val STOP = "com.seeksky.yourdevice.gestures.STOP"
        internal const val CLOSE = "com.seeksky.yourdevice.gestures.CLOSE"
        internal const val SCRIPT_ID = "scriptId"
        internal const val PREVIEW = "preview"
        internal const val RUN_ID = "runId"
        private const val CHANNEL = "gesture_scripts"
        private const val NOTIFICATION_ID = 204
        private val mutableSession = MutableStateFlow(GestureSession())
        private val revision = MutableStateFlow(0)
        internal val session = mutableSession.asStateFlow()
        internal val scriptsRevision = revision.asStateFlow()

        internal fun canShowStopNotification(context: Context): Boolean =
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
}
