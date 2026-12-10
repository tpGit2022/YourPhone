package com.seeksky.yourdevice.gestures

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seeksky.yourdevice.AppsViewModel
import com.seeksky.yourdevice.ConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun GestureScriptsScreen(viewModel: AppsViewModel, onOpenShizuku: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { GestureScriptStore(context) }
    val settingsStore = remember(context) { GestureSettingsStore(context) }
    val appState by viewModel.state.collectAsStateWithLifecycle()
    val session by GestureOverlayService.session.collectAsStateWithLifecycle()
    val revision by GestureOverlayService.scriptsRevision.collectAsStateWithLifecycle()
    var localRevision by remember { mutableStateOf(0) }
    val scripts by produceState(emptyList(), revision, localRevision) {
        value = withContext(Dispatchers.IO) { store.list() }
    }
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var noticesGranted by remember { mutableStateOf(GestureOverlayService.canShowStopNotification(context)) }
    var deleteTarget by remember { mutableStateOf<GestureScript?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var attemptedNotification by rememberSaveable { mutableStateOf(false) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val exportDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.yourdevice.script")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { store.export(id, it) }
                    }
                }
                Toast.makeText(context, if (result.isSuccess) "脚本已导出" else "无法导出脚本", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        noticesGranted = GestureOverlayService.canShowStopNotification(context)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlayGranted = Settings.canDrawOverlays(context)
        noticesGranted = GestureOverlayService.canShowStopNotification(context)
    }

    fun launchEditor(id: String? = null, preview: Boolean = false) {
        if (!overlayGranted) {
            context.openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()))
            return
        }
        val intent = Intent(context, GestureOverlayService::class.java).apply {
            action = GestureOverlayService.EDIT
            putExtra(GestureOverlayService.SCRIPT_ID, id)
            putExtra(GestureOverlayService.PREVIEW, preview)
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure {
            Toast.makeText(context, it.message ?: "无法启动悬浮工具栏", Toast.LENGTH_LONG).show()
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("header") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("YourDevice", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { showSettings = true }) { Text("全局设置") }
                }
                Text("模拟点击", Modifier.padding(top = 8.dp, bottom = 10.dp), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            }
            if (!overlayGranted || !noticesGranted || appState.connection != ConnectionState.READY) {
                item("permissions") {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!overlayGranted) {
                                Text("允许悬浮窗后，可在其他 App 上摆放动作标记。")
                                TextButton(onClick = { launchEditor() }) { Text("允许悬浮窗") }
                            }
                            if (!noticesGranted) {
                                Text("允许通知后，才能在回放期间随时停止。")
                                TextButton(onClick = {
                                    if (Build.VERSION.SDK_INT >= 33 && !attemptedNotification &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        attemptedNotification = true
                                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        context.openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                    }
                                }) { Text("允许通知") }
                            }
                            if (appState.connection != ConnectionState.READY) {
                                Text("回放需要 Shizuku 运行并授权。")
                                val canAuthorize = appState.connection == ConnectionState.NEEDS_PERMISSION
                                TextButton(onClick = if (canAuthorize) viewModel::requestPermission else onOpenShizuku) {
                                    Text(if (canAuthorize) "授权 Shizuku" else "打开 Shizuku")
                                }
                            }
                        }
                    }
                }
            }
            item("start") {
                if (session.active) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(session.message, Modifier.weight(1f))
                            TextButton(onClick = {
                                val action = when {
                                    session.playing -> GestureOverlayService.STOP
                                    session.recordingId != null -> GestureOverlayService.STOP_RECORDING
                                    else -> GestureOverlayService.CLOSE
                                }
                                context.startService(Intent(context, GestureOverlayService::class.java).setAction(action)
                                    .putExtra(GestureOverlayService.RUN_ID, session.runId)
                                    .putExtra(GestureOverlayService.RECORDING_ID, session.recordingId))
                            }) {
                                Text(when {
                                    session.playing -> "停止"
                                    session.recordingId != null -> "结束录制"
                                    else -> "关闭"
                                })
                            }
                        }
                    }
                } else {
                    Button(onClick = { launchEditor() }, modifier = Modifier.fillMaxWidth()) { Text("新建脚本") }
                    session.message.takeIf { it.isNotBlank() }?.let {
                        Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item("heading") { Text("已保存脚本", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            if (scripts.isEmpty()) {
                item("empty") { Text("还没有保存的脚本", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(scripts, key = { it.id }) { script ->
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 10.dp)) {
                        Text(script.displayName, style = MaterialTheme.typography.titleMedium)
                        Text("${script.steps.size} 个动作 · 执行 ${script.repeatCount} 轮", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(enabled = !session.active, onClick = { deleteTarget = script }) { Text("删除") }
                            TextButton(enabled = !session.active, onClick = {
                                exportId = script.id
                                exportDocument.launch(script.displayName)
                            }) { Text("导出") }
                            TextButton(enabled = !session.active, onClick = { launchEditor(script.id) }) { Text("编辑") }
                            TextButton(enabled = !session.active, onClick = { launchEditor(script.id, preview = true) }) { Text("准备运行") }
                        }
                    }
                }
            }
        }
    }

    if (showSettings) {
        GestureSettingsDialog(settingsStore.read(), onDismiss = { showSettings = false }) { settings ->
            settingsStore.save(settings)
            showSettings = false
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除脚本？") },
            text = { Text(target.displayName) },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { store.delete(target.id) }
                        localRevision++
                    }
                }) { Text("删除") }
            },
        )
    }
}

@Composable
private fun GestureSettingsDialog(initial: GestureSettings, onDismiss: () -> Unit, onSave: (GestureSettings) -> Unit) {
    var opacity by rememberSaveable { mutableStateOf(initial.toolbarOpacity) }
    var offsetEnabled by rememberSaveable { mutableStateOf(initial.randomOffset) }
    var offset by rememberSaveable { mutableStateOf(initial.offsetDp.toString()) }
    var swipe by rememberSaveable { mutableStateOf(initial.swipeDuration.toString()) }
    var actionCount by rememberSaveable { mutableStateOf(initial.defaultActionRepeatCount.toString()) }
    var actionWait by rememberSaveable { mutableStateOf(initial.defaultActionWaitBefore.toString()) }
    var listCount by rememberSaveable { mutableStateOf(initial.defaultListRepeatCount.toString()) }
    var listWait by rememberSaveable { mutableStateOf(initial.defaultListWaitBefore.toString()) }
    val offsetValue = offset.toIntOrNull()?.takeIf { it in GestureSettings.OFFSET_RANGE }
    val swipeValue = swipe.toIntOrNull()?.takeIf { it in GestureAction.SWIPE.durationRange }
    val actionCountValue = actionCount.toIntOrNull()?.takeIf { it in EXECUTION_COUNT_RANGE }
    val actionWaitValue = actionWait.toIntOrNull()?.takeIf { it in EXECUTION_WAIT_RANGE }
    val listCountValue = listCount.toIntOrNull()?.takeIf { it in EXECUTION_COUNT_RANGE }
    val listWaitValue = listWait.toIntOrNull()?.takeIf { it in EXECUTION_WAIT_RANGE }
    val opacityRange = GestureSettings.OPACITY_RANGE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模拟点击全局设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("悬浮窗不透明度 · $opacity%", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = opacity.toFloat(),
                    onValueChange = { opacity = it.roundToInt() },
                    valueRange = opacityRange.first.toFloat()..opacityRange.last.toFloat(),
                    steps = (opacityRange.last - opacityRange.first) / 5 - 1,
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("点击坐标随机偏移", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = offsetEnabled, onCheckedChange = { offsetEnabled = it })
                }
                if (offsetEnabled) {
                    NumberSetting("最大偏移（dp）", offset, GestureSettings.OFFSET_RANGE, offsetValue == null) { offset = it }
                }
                NumberSetting("默认滑动时长（毫秒）", swipe, GestureAction.SWIPE.durationRange, swipeValue == null) { swipe = it }
                Text("执行默认值用于新建的动作和动作列表。", style = MaterialTheme.typography.bodySmall)
                NumberSetting("动作默认执行次数", actionCount, EXECUTION_COUNT_RANGE, actionCountValue == null) { actionCount = it }
                NumberSetting("动作默认执行前等待（ms）", actionWait, EXECUTION_WAIT_RANGE, actionWaitValue == null) { actionWait = it }
                NumberSetting("列表默认执行次数", listCount, EXECUTION_COUNT_RANGE, listCountValue == null) { listCount = it }
                NumberSetting("列表默认每轮前等待（ms）", listWait, EXECUTION_WAIT_RANGE, listWaitValue == null) { listWait = it }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            Button(
                enabled = (!offsetEnabled || offsetValue != null) && swipeValue != null &&
                    actionCountValue != null && actionWaitValue != null && listCountValue != null && listWaitValue != null,
                onClick = {
                    onSave(initial.copy(
                        toolbarOpacity = opacity,
                        randomOffset = offsetEnabled,
                        offsetDp = offsetValue ?: initial.offsetDp,
                        swipeDuration = swipeValue ?: return@Button,
                        defaultActionRepeatCount = actionCountValue ?: return@Button,
                        defaultActionWaitBefore = actionWaitValue ?: return@Button,
                        defaultListRepeatCount = listCountValue ?: return@Button,
                        defaultListWaitBefore = listWaitValue ?: return@Button,
                    ))
                },
            ) { Text("保存") }
        },
    )
}

@Composable
private fun NumberSetting(label: String, text: String, range: IntRange, error: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = { value -> if (value.length <= range.last.toString().length && value.all { it in '0'..'9' }) onChange(value) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        supportingText = if (error) ({ Text("请输入 ${range.first}–${range.last}") }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        isError = error,
    )
}

private fun Context.openSettings(intent: Intent) {
    runCatching { startActivity(intent) }.onFailure {
        Toast.makeText(this, "无法打开系统设置", Toast.LENGTH_SHORT).show()
    }
}
