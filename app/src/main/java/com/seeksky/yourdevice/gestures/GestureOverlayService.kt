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
import android.view.Gravity
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import rikka.shizuku.Shizuku

internal data class GestureSession(
    val active: Boolean = false,
    val runId: String? = null,
    val message: String = "",
    val recordingId: String? = null,
) {
    val playing: Boolean get() = runId != null
}

private class ActiveGestureRecording(context: Context) {
    val id = UUID.randomUUID().toString()
    val runner = GesturePlayback(context)
    var job: Job? = null
    var stopMessage: String? = null
}

private class ActiveGestureRun(context: Context, val singleActionIndex: Int?) {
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
    private var activeRecording: ActiveGestureRecording? = null
    private var opening = false
    private val settingsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        windows.setToolbarOpacity(settingsStore.read().toolbarOpacity)
    }
    private val binderDead = Shizuku.OnBinderDeadListener {
        scope.launch {
            activeRun?.let { stopPlayback(it.id, "Shizuku 已断开，回放已停止") }
            activeRecording?.let { stopRecording(it.id, "Shizuku 已断开，录制已停止") }
        }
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
                        script = if (id == null) {
                            val defaults = settingsStore.read()
                            GestureScript(
                                screen = windows.screen(),
                                repeatCount = defaults.defaultListRepeatCount,
                                waitBefore = defaults.defaultListWaitBefore,
                            )
                        } else {
                            withContext(Dispatchers.IO) { store.read(id) }
                        }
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
            STOP_RECORDING -> intent.getStringExtra(RECORDING_ID)?.let { stopRecording(it) }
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
        val recording = activeRecording
        if (recording != null) {
            if (!matches) stopRecording(recording.id, "屏幕方向或尺寸已变化，录制已停止")
        } else if (run != null) {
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
            "录制动作" to ::startRecording,
            "动作列表" to { showActions() },
            (if (showMarks) "隐藏标记" else "显示标记") to {
                showMarks = !showMarks
                renderEditor()
            },
            "保存" to { saveScript() },
            "运行" to { runScript() },
            "关闭" to ::requestClose,
        ))
        if (showMarks && current.screen == windows.screen()) {
            windows.marks(current.steps, onMove = { index, end, point ->
                val step = script?.steps?.getOrNull(index) ?: return@marks
                replaceStep(index, if (end) step.copy(end = point) else step.copy(start = point))
            }, onEdit = { editAction(it) })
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
                    val defaults = settingsStore.read()
                    val step = active.screen.newStep(action, active.steps.size).copy(
                        repeatCount = defaults.defaultActionRepeatCount,
                        waitBefore = defaults.defaultActionWaitBefore,
                    )
                    updateSteps(active.steps + step.withLongPressMinimum())
                    showMarks = true
                    renderEditor()
                })
            }
            addView(windows.button("取消", onClick = windows::closePanel))
        }
    }

    private fun GestureStep.withLongPressMinimum(): GestureStep {
        if (action != GestureAction.LONG_PRESS) return this
        val timeout = ViewConfiguration.getLongPressTimeout() + 80
        return copy(duration = maxOf(duration, timeout).coerceIn(action.durationRange))
    }

    private fun startRecording() {
        val current = script ?: return
        if (saving || activeRun != null || activeRecording != null) return
        if (current.screen != windows.screen()) {
            showMessage("请先恢复到编辑脚本时的屏幕方向和尺寸")
            return
        }
        if (!canShowStopNotification(this)) {
            showMessage("请在模拟点击页允许通知，以便随时结束录制")
            return
        }

        val recording = ActiveGestureRecording(this)
        activeRecording = recording
        recording.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var count = 0
            var failureMessage: String? = null
            val captured = Channel<GestureStep>()
            try {
                windows.clear()
                publish("正在连接 Shizuku，准备录制", recordingId = recording.id)
                recording.runner.connect()
                while (true) {
                    check(current.screen == windows.screen()) { "屏幕方向或尺寸已变化，录制已停止" }
                    windows.showRecording(
                        count,
                        onCapture = { captured.trySend(it) },
                        onUnsupported = { showMessage("请选择单指点击、长按或直线滑动") },
                        onStop = { stopRecording(recording.id) },
                    )
                    publish("正在录制 · 已添加 $count 个动作", recordingId = recording.id)
                    val step = captured.receive()
                    windows.hideRecording()
                    publish("正在转发${step.action.title}…", recordingId = recording.id)
                    // Give the input dispatcher time to drop the removed overlay window.
                    delay(80)
                    check(current.screen == windows.screen()) { "屏幕方向或尺寸已变化，录制已停止" }
                    recording.runner.perform(step)
                    val active = checkNotNull(script)
                    val defaults = settingsStore.read()
                    updateSteps(active.steps + step.copy(
                        repeatCount = defaults.defaultActionRepeatCount,
                        waitBefore = defaults.defaultActionWaitBefore,
                    ))
                    showMarks = true
                    count++
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failureMessage = failure.message ?: "录制失败"
            } finally {
                captured.cancel()
                windows.hideRecording()
                withContext(NonCancellable) {
                    recording.runner.cancel()
                    recording.runner.close()
                    if (activeRecording === recording) {
                        activeRecording = null
                        if (script != null) {
                            val result = recording.stopMessage ?: failureMessage ?: "录制结束，已添加 $count 个动作"
                            renderEditor(result)
                            if (count > 0 && current.screen == windows.screen()) showActions()
                            showMessage(result)
                        }
                    }
                }
            }
        }
    }

    private fun stopRecording(id: String, message: String? = null) {
        val recording = activeRecording ?: return
        if (recording.id != id || recording.job?.isActive != true) return
        recording.stopMessage = message
        windows.hideRecording()
        recording.job?.cancel()
        scope.launch { recording.runner.cancel() }
    }

    private fun showActions(scrollY: Int = 0) {
        val current = script ?: return
        windows.showPanel("动作列表", alignStart = true, draggable = true, scrollY = scrollY) {
            addView(windows.button("列表设置 · ${current.repeatCount} 次", alignStart = true, onClick = ::editLoop))
            if (current.steps.isEmpty()) addView(windows.label("还没有动作"))
            current.steps.forEachIndexed { index, step ->
                val row = windows.row()
                val details = buildList {
                    if (!step.enabled) add("已禁用")
                    if (step.followGlobalSwipeDuration) add("跟随全局")
                    else if (step.duration > 0) add("${step.duration} ms")
                    if (step.repeatCount > 1) add("${step.repeatCount} 次")
                    if (step.waitBefore > 0) add("${step.waitBefore}ms")
                }
                val title = "${index + 1}. ${step.action.title}"
                val summary = if (details.isEmpty()) title else "$title\n${details.joinToString(" · ")}"
                row.addView(windows.label(summary).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.6f))

                fun addControl(text: String, onClick: () -> Unit) =
                    windows.button(text, alignStart = true, onClick = onClick).apply {
                        contentDescription = "$text ${index + 1}. ${step.action.title}"
                        row.addView(this, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    }

                addControl("编辑") {
                    val position = windows.panelScrollY
                    editAction(index) { showActions(position) }
                }
                addControl("运行") { runScript(singleActionIndex = index) }.apply {
                    isEnabled = step.enabled
                    if (!isEnabled) alpha = 0.5f
                }
                addControl(if (step.enabled) "禁用" else "启用") { toggleAction(index) }
                addControl("删除") { deleteAction(index) }
                addControl("上下") { showMoveOptions(index) }.apply {
                    contentDescription = "上下移动 $title"
                    isEnabled = current.steps.size > 1
                    if (!isEnabled) alpha = 0.5f
                }
                addView(row)
            }
            addView(windows.button("完成", alignStart = true) { renderEditor() })
        }
    }

    private fun editAction(index: Int, onClose: () -> Unit = windows::closePanel) {
        val current = script ?: return
        val step = current.steps.getOrNull(index) ?: return
        val actions = GestureAction.entries.filter { it != GestureAction.WAIT || it == step.action }
        windows.showPanel("编辑第 ${index + 1} 个动作", focusable = true) {
            var selectedAction = step.action
            var durationInput: EditText? = null
            var globalDuration: CheckBox? = null
            val parameters = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            fun stepForSelectedAction(base: GestureStep): GestureStep {
                if (base.action == selectedAction) return base
                return current.screen.changeAction(base, selectedAction, index).withLongPressMinimum()
            }

            fun showParameters() {
                val draft = stepForSelectedAction(script?.steps?.getOrNull(index) ?: step)
                parameters.removeAllViews()
                if (draft.action.usesPoint) {
                    val coordinates = "落点 (${draft.start.x}, ${draft.start.y})" +
                        if (draft.action == GestureAction.SWIPE) " → (${draft.end.x}, ${draft.end.y})" else ""
                    parameters.addView(windows.label(coordinates))
                }
                val swipeDuration = if (draft.action == GestureAction.SWIPE) settingsStore.read().swipeDuration else null
                globalDuration = swipeDuration?.let {
                    windows.checkBox("跟随全局滑动时长（$it 毫秒）", draft.followGlobalSwipeDuration).also(parameters::addView)
                }
                durationInput = draft.action.parameter?.let {
                    val displayedDuration = if (draft.followGlobalSwipeDuration) swipeDuration ?: draft.duration else draft.duration
                    parameters.addNumberField("$it（ms）", displayedDuration)
                }?.apply {
                    isEnabled = globalDuration?.isChecked != true
                }
                globalDuration?.setOnCheckedChangeListener { _, checked -> durationInput?.isEnabled = !checked }
            }

            addView(windows.label("动作类型"))
            addView(windows.actionChoices(actions, selectedAction) { action ->
                if (action != selectedAction) {
                    selectedAction = action
                    showParameters()
                }
            })
            addView(parameters)
            showParameters()
            val count = addNumberField("执行次数", step.repeatCount)
            val wait = addNumberField("每次执行前等待（ms）", step.waitBefore)
            addView(windows.button("完成", primary = true) {
                val currentStep = script?.steps?.getOrNull(index) ?: return@button
                val draft = stepForSelectedAction(currentStep)
                val follows = globalDuration?.isChecked == true
                val input = durationInput
                val duration = if (input == null || follows) draft.duration
                    else input.readNumber(draft.action.durationRange) ?: return@button
                val repetitions = count.readNumber(EXECUTION_COUNT_RANGE) ?: return@button
                val millis = wait.readNumber(EXECUTION_WAIT_RANGE) ?: return@button
                replaceStep(index, draft.copy(
                    duration = duration,
                    followGlobalSwipeDuration = follows,
                    repeatCount = repetitions,
                    waitBefore = millis,
                ))
                renderEditor()
                onClose()
            })
            addView(windows.button("取消", onClick = onClose))
        }
    }

    private fun editLoop() {
        val current = script ?: return
        val position = windows.panelScrollY
        windows.showPanel("列表设置", focusable = true) {
            val count = addNumberField("列表执行次数", current.repeatCount)
            val wait = addNumberField("每轮开始前等待（ms）", current.waitBefore)
            if (!current.waitBeforeFirstRound && current.waitBefore > 0) {
                addView(windows.label("旧脚本从第二轮开始等待。应用后，第一轮也按此时间等待。"))
            }
            addView(windows.button("应用", primary = true) {
                val repetitions = count.readNumber(EXECUTION_COUNT_RANGE) ?: return@button
                val millis = wait.readNumber(EXECUTION_WAIT_RANGE) ?: return@button
                val previous = checkNotNull(script)
                val updated = previous.copy(repeatCount = repetitions, waitBefore = millis, waitBeforeFirstRound = true)
                if (previous != updated) {
                    script = updated
                    dirty = true
                }
                showActions(position)
            })
            addView(windows.button("取消") { showActions(position) })
        }
    }

    private fun LinearLayout.addNumberField(label: String, value: Int): EditText {
        addView(windows.label(label))
        return windows.edit(value.toString(), label).apply { inputType = InputType.TYPE_CLASS_NUMBER }.also(::addView)
    }

    private fun EditText.readNumber(range: IntRange): Int? {
        val value = text.toString().toIntOrNull()?.takeIf { it in range }
        if (value == null) error = "请输入 ${range.first}–${range.last}"
        return value
    }

    private fun toggleAction(index: Int) {
        val step = script?.steps?.getOrNull(index) ?: return
        val position = windows.panelScrollY
        replaceStep(index, step.copy(enabled = !step.enabled))
        showActions(position)
    }

    private fun deleteAction(index: Int) {
        val current = script ?: return
        val position = windows.panelScrollY
        updateSteps(current.steps.toMutableList().apply { removeAt(index) })
        renderEditor()
        showActions(position)
    }

    private fun showMoveOptions(index: Int) {
        val current = script ?: return
        val position = windows.panelScrollY
        fun moveTo(target: Int) {
            val steps = script?.steps ?: return
            updateSteps(steps.toMutableList().apply { add(target, removeAt(index)) })
            renderEditor()
            showActions(position)
        }
        windows.showPanel("移动第 ${index + 1} 个动作", alignStart = true) {
            if (index > 0) addView(windows.button("上移", alignStart = true) { moveTo(index - 1) })
            if (index < current.steps.lastIndex) addView(windows.button("下移", alignStart = true) { moveTo(index + 1) })
            addView(windows.button("取消", alignStart = true) { showActions(position) })
        }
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
        activeRecording?.let {
            stopRecording(it.id)
            return
        }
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

    private fun runScript(singleActionIndex: Int? = null) {
        val original = script ?: return
        if (saving || activeRun != null || activeRecording != null) return
        val listPosition = if (singleActionIndex != null) windows.panelScrollY else null
        val current = if (singleActionIndex == null) original else {
            val step = original.steps.getOrNull(singleActionIndex) ?: return
            original.copy(steps = listOf(step), repeatCount = 1, waitBefore = 0)
        }
        val problem = runCatching {
            current.validate()
            check(current.steps.any { it.enabled }) { "请先启用至少一个动作" }
            check(current.screen == windows.screen()) { "请先恢复到编辑脚本时的屏幕方向和尺寸" }
            check(canShowStopNotification(this)) { "请在模拟点击页允许通知，以便回放时停止" }
        }.exceptionOrNull()
        if (problem != null) {
            showMessage(problem.message.orEmpty())
            return
        }
        val run = ActiveGestureRun(this, singleActionIndex)
        val settings = settingsStore.read()
        val density = resources.displayMetrics.density
        activeRun = run
        // Enter the cleanup scope before Stop can cancel the first dispatch.
        run.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var outcome = if (singleActionIndex == null) "回放完成" else "单个动作运行完成"
            try {
                windows.clear()
                windows.showPlaybackControl(onPause = { togglePause(run) }, onStop = { stopPlayback(run.id) })
                publishRun(run)
                yield()
                run.control.awaitRunning()
                run.runner.connect()
                delay(250)
                run.control.replay(
                    current,
                    perform = { step ->
                        check(current.screen == windows.screen()) { "屏幕方向或尺寸已变化，回放已停止" }
                        val input = step.forPlayback(settings, current.screen, density)
                        if (input.action.usesPoint && windows.avoidPlaybackTouch(input.start)) {
                            delay(80)
                            run.control.awaitRunning()
                        }
                        run.runner.perform(input)
                    },
                    onStepStart = { round, index, repetition ->
                        val step = current.steps[index]
                        val count = if (step.repeatCount > 1) " · 第 $repetition/${step.repeatCount} 次" else ""
                        run.progress = if (singleActionIndex == null) {
                            "第 $round/${current.repeatCount} 轮 · ${index + 1}/${current.steps.size} · ${step.action.title}$count"
                        } else {
                            "运行 ${singleActionIndex + 1}. ${step.action.title}$count"
                        }
                        publishRun(run)
                    },
                    onRoundWait = { round ->
                        run.progress = "等待第 $round/${current.repeatCount} 轮开始"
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
                            if (listPosition != null && script != null) showActions(listPosition)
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

    private fun stopPlayback(runId: String, message: String? = null) {
        val run = activeRun ?: return
        if (run.id != runId || !run.control.stop()) return
        run.stopMessage = message ?: if (run.singleActionIndex == null) "整份脚本已停止" else "单个动作已停止"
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
            GestureRunState.STOPPED -> if (run.singleActionIndex == null) "正在停止整份脚本…" else "正在停止单个动作…"
        }
        publish(message, run.id)
    }

    private fun publish(message: String, runId: String? = null, recordingId: String? = null) {
        mutableSession.value = GestureSession(active = true, runId = runId, message = message, recordingId = recordingId)
        val command = Intent(this, GestureOverlayService::class.java)
        val stopLabel = when {
            runId != null -> {
                command.setAction(STOP).setData("yourdevice://gesture/stop/$runId".toUri()).putExtra(RUN_ID, runId)
                "停止"
            }
            recordingId != null -> {
                command.setAction(STOP_RECORDING).setData("yourdevice://gesture/recording/$recordingId".toUri())
                    .putExtra(RECORDING_ID, recordingId)
                "结束录制"
            }
            else -> {
                command.setAction(CLOSE)
                "关闭工具栏"
            }
        }
        val pending = PendingIntent.getService(this, 0, command, PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(script?.displayName ?: "YourDevice 手势脚本")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, stopLabel, pending)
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
        val recording = activeRecording
        activeRecording = null
        recording?.runner?.close()
        scope.cancel()
        windows.clear()
        if (mutableSession.value.active) mutableSession.value = GestureSession()
        super.onDestroy()
    }

    companion object {
        internal const val EDIT = "com.seeksky.yourdevice.gestures.EDIT"
        internal const val STOP = "com.seeksky.yourdevice.gestures.STOP"
        internal const val STOP_RECORDING = "com.seeksky.yourdevice.gestures.STOP_RECORDING"
        internal const val CLOSE = "com.seeksky.yourdevice.gestures.CLOSE"
        internal const val SCRIPT_ID = "scriptId"
        internal const val PREVIEW = "preview"
        internal const val RUN_ID = "runId"
        internal const val RECORDING_ID = "recordingId"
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
