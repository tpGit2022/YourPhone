package com.seeksky.yourdevice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AppFilter(val title: String) {
    ALL("全部"), USER("普通应用"), SYSTEM("系统应用"), DISABLED("已禁用"),
}

// A gesture handled by a chip row should stop there even at the row's ends.
private val chipRowScroll = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(available.x, 0f)
}

@Composable
internal fun AppsScreen(viewModel: AppsViewModel, active: Boolean, onOpenShizuku: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel, active) {
        if (active) viewModel.notices.collect { snackbar.showSnackbar(it) }
    }

    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AppFilter.ALL) }
    val space = state.space
    var focusedPackage by rememberSaveable(space?.id, state.connection) { mutableStateOf<String?>(null) }
    var pending by rememberSaveable(space?.id, focusedPackage) { mutableStateOf<PackageAction?>(null) }
    val focusedApp = state.apps.firstOrNull { it.packageName == focusedPackage }
    val ready = state.connection == ConnectionState.READY
    val canOperate = ready && !state.loading && !state.working && state.loadError == null
    val spaceTabs = remember(state.spaces) {
        state.spaces.sortedBy { item ->
            when {
                item.id == 0 -> 0
                item.cloneParentId == 0 || item.name == "分身应用" -> 1
                item.name == "隐私空间" -> 2
                item.name == "平行空间" -> 3
                else -> 4
            }
        }
    }
    val visibleApps = remember(state.apps, query, filter) {
        val term = query.trim()
        state.apps.filter { app ->
            val matchesFilter = when (filter) {
                AppFilter.ALL -> true
                AppFilter.USER -> !app.isSystem
                AppFilter.SYSTEM -> app.isSystem
                AppFilter.DISABLED -> !app.isEnabled
            }
            matchesFilter && (app.label.contains(term, ignoreCase = true) || app.packageName.contains(term, ignoreCase = true))
        }
    }
    val hasAppRows = ready && space != null && state.loadError == null && visibleApps.isNotEmpty()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (hasAppRows && listState.canScrollBackward) {
                FloatingActionButton(onClick = {
                    scrollScope.launch { listState.animateScrollToItem(0) }
                }) {
                    Symbol(Graphic.ARROW_UP, "返回顶部", MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 20.dp, end = 20.dp, top = 14.dp,
                    bottom = if (hasAppRows) 88.dp else 28.dp,
                ),
            ) {
                item("header") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Image(painterResource(R.drawable.ic_launcher), contentDescription = null, Modifier.size(29.dp))
                        Text(
                            "YourDevice",
                            Modifier.weight(1f).padding(start = 9.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        FilledTonalIconButton(
                            onClick = viewModel::refresh,
                            enabled = ready && !state.loading && !state.working,
                        ) { Symbol(Graphic.REFRESH, "刷新") }
                    }
                    Text(
                        "应用管理",
                        Modifier.padding(top = 12.dp, bottom = 20.dp),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                item("connection") {
                    ConnectionCard(state.connection, viewModel::requestPermission, onOpenShizuku)
                }
                if (ready) {
                    if (state.spaces.isNotEmpty()) {
                        item("spaces") {
                            SectionTitle("设备空间", Modifier.padding(top = 24.dp, bottom = 8.dp))
                            LazyRow(
                                modifier = Modifier.nestedScroll(chipRowScroll),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(spaceTabs, key = { it.id }) { item ->
                                    FilterChip(
                                        selected = item == space,
                                        onClick = { viewModel.selectSpace(item) },
                                        enabled = !state.working,
                                        label = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        modifier = Modifier.widthIn(max = 200.dp),
                                        shape = CircleShape,
                                    )
                                }
                            }
                        }
                        item("search") {
                            SearchBar(query, onQuery = { query = it })
                            LazyRow(
                                modifier = Modifier.nestedScroll(chipRowScroll),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(AppFilter.entries, key = { it.name }) { item ->
                                    FilterChip(
                                        selected = filter == item,
                                        onClick = { filter = item },
                                        label = { Text(item.title) },
                                        shape = CircleShape,
                                    )
                                }
                            }
                        }
                    }
                    if (state.loading || state.busy != null || state.installingClone) {
                        item("progress") {
                            Column(Modifier.padding(vertical = 14.dp)) {
                                val progress = when {
                                    state.installingClone -> "正在安装分身…"
                                    state.busy != null -> "正在${state.busy?.label}…"
                                    else -> "正在读取应用…"
                                }
                                Text(progress, style = MaterialTheme.typography.bodySmall)
                                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                            }
                        }
                    }
                    state.loadError?.let { detail ->
                        item("error") { LoadError(detail, viewModel::refresh) }
                    }
                    if (state.loadError == null && space != null && (!state.loading || visibleApps.isNotEmpty())) {
                        item("applicationCount") {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SectionTitle("应用")
                                Text("${visibleApps.size} 个", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        if (visibleApps.isEmpty()) {
                            item("empty") {
                                val message = if (query.isNotBlank() || filter != AppFilter.ALL) "没有符合条件的应用" else "此空间没有可列出的应用"
                                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(24.dp)) {
                                    Text(message, Modifier.fillMaxWidth().padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        itemsIndexed(visibleApps, key = { _, app -> "${space.id}:${app.packageName}" }) { index, app ->
                            ApplicationRow(app, index, visibleApps.lastIndex, canOperate) { focusedPackage = app.packageName }
                        }
                    }
                }
            }
        }
    }

    if (active && ready && focusedApp != null && space != null) {
        val action = pending
        if (action == null) {
            val offerClone = space.id == 0 && state.ownerClone != null
            AppDetails(
                focusedApp, space, canOperate,
                onDismiss = { focusedPackage = null },
                onOpenAppSettings = { viewModel.openAppSettings(space, focusedApp) },
                onInstallClone = if (offerClone) ({
                    viewModel.installClone(space, focusedApp)
                    focusedPackage = null
                }) else null,
            ) { picked ->
                if (picked == PackageAction.ENABLE || (picked == PackageAction.DISABLE && !focusedApp.isSystem)) {
                    viewModel.applyAction(space, focusedApp, picked)
                    focusedPackage = null
                } else {
                    pending = picked
                }
            }
        } else {
            ConfirmAction(action, focusedApp, space, canOperate, onDismiss = { pending = null }) {
                viewModel.applyAction(space, focusedApp, action)
                pending = null
                focusedPackage = null
            }
        }
    }

    val actionError = state.actionError.takeIf { active }
    actionError?.let { detail ->
        AlertDialog(
            onDismissRequest = viewModel::dismissActionError,
            title = { Text("操作未确认") },
            text = { Text(detail, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = viewModel::dismissActionError) { Text("知道了") } },
        )
    }
}

@Composable
private fun ConnectionCard(connection: ConnectionState, onAuthorize: () -> Unit, onOpenShizuku: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ready = connection == ConnectionState.READY
    val title = when (connection) {
        ConnectionState.CHECKING -> "正在检查 Shizuku"
        ConnectionState.STOPPED -> "Shizuku 服务未启动"
        ConnectionState.NEEDS_PERMISSION -> "Shizuku 待授权"
        ConnectionState.PERMISSION_BLOCKED -> "Shizuku 授权未通过"
        ConnectionState.UNSUPPORTED -> "Shizuku 版本过旧"
        ConnectionState.READY -> "Shizuku 已连接"
    }
    val detail = when (connection) {
        ConnectionState.STOPPED -> "在 Shizuku 中启动服务，然后返回这里授权。"
        ConnectionState.NEEDS_PERMISSION -> "授权后即可读取设备空间并管理应用。"
        ConnectionState.PERMISSION_BLOCKED -> "请在 Shizuku 的授权管理中允许 YourDevice。"
        ConnectionState.UNSUPPORTED -> "请更新到 Shizuku 11 或更新版本。"
        else -> null
    }
    val action = when (connection) {
        ConnectionState.NEEDS_PERMISSION -> "授权" to onAuthorize
        ConnectionState.STOPPED, ConnectionState.PERMISSION_BLOCKED, ConnectionState.UNSUPPORTED -> "打开 Shizuku" to onOpenShizuku
        else -> null
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        color = if (ready) colors.tertiaryContainer else colors.primaryContainer,
        contentColor = if (ready) colors.onTertiaryContainer else colors.onPrimaryContainer,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    Modifier.size(50.dp).background(if (ready) colors.tertiary else colors.primary, RoundedCornerShape(19.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Symbol(if (ready) Graphic.CHECK else Graphic.LINK, color = if (ready) colors.onTertiary else colors.onPrimary)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium)
                }
            }
            action?.let { (label, callback) ->
                Button(onClick = callback, modifier = Modifier.align(Alignment.End)) { Text(label) }
            }
        }
    }
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    TextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 5.dp),
        singleLine = true,
        placeholder = { Text("搜索应用名或包名") },
        leadingIcon = { Symbol(Graphic.SEARCH) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Symbol(Graphic.CLOSE, "清空搜索") }
        },
        shape = RoundedCornerShape(26.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun ApplicationRow(app: DeviceApp, index: Int, lastIndex: Int, enabled: Boolean, onClick: () -> Unit) {
    val top = if (index == 0) 24.dp else 6.dp
    val bottom = if (index == lastIndex) 24.dp else 6.dp
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PackageIcon(app.packageName, app.label)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                if (app.packageName != app.label) {
                    Text(
                        app.packageName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (app.isSystem || !app.isEnabled) {
                StatusLabel(if (!app.isEnabled) "已禁用" else "系统")
            }
            Symbol(Graphic.CHEVRON)
        }
    }
}

@Composable
private fun StatusLabel(text: String) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun PackageIcon(packageName: String, label: String) {
    val manager = LocalContext.current.applicationContext.packageManager
    val icon by produceState<ImageBitmap?>(null, packageName) {
        value = withContext(Dispatchers.IO) {
            runCatching { manager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull()
        }
    }
    Box(
        Modifier.size(44.dp).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(15.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.size(34.dp))
        } else {
            val initial = label.substringAfterLast('.').take(1).uppercase()
            Text(initial, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun LoadError(detail: String, retry: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(top = 14.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            SectionTitle("读取失败")
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = retry, modifier = Modifier.align(Alignment.End)) { Text("重试") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AppDetails(
    app: DeviceApp,
    space: DeviceSpace,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onInstallClone: (() -> Unit)?,
    onAction: (PackageAction) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                PackageIcon(app.packageName, app.label)
                Column(Modifier.weight(1f)) {
                    Text(app.label, style = MaterialTheme.typography.headlineSmall)
                    Text(app.packageName, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                StatusLabel(if (app.isSystem) "系统应用" else "普通应用")
                StatusLabel(if (app.isEnabled) "已启用" else "已禁用")
                TextButton(onClick = onOpenAppSettings, enabled = enabled) { Text("应用设置") }
                onInstallClone?.let { TextButton(onClick = it, enabled = enabled) { Text("安装分身") } }
            }
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("所属空间", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${space.name} · ${space.id}", style = MaterialTheme.typography.labelLarge)
                }
            }
            val toggle = if (app.isEnabled) PackageAction.DISABLE else PackageAction.ENABLE
            Button(onClick = { onAction(toggle) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(toggle.label) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onAction(PackageAction.CLEAR) }, enabled = enabled, modifier = Modifier.weight(1f)) {
                    Text(PackageAction.CLEAR.label)
                }
                OutlinedButton(
                    onClick = { onAction(PackageAction.UNINSTALL) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(PackageAction.UNINSTALL.label) }
            }
        }
    }
}

@Composable
private fun ConfirmAction(action: PackageAction, app: DeviceApp, space: DeviceSpace, enabled: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val effect = when (action) {
        PackageAction.UNINSTALL -> "该空间内的应用及其本地数据将被移除。"
        PackageAction.CLEAR -> "该空间内的登录状态、设置和本地应用数据将被清除。"
        PackageAction.DISABLE -> "禁用系统应用可能影响该空间的部分系统功能。"
        PackageAction.ENABLE -> "该应用将在所选空间启用。"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${action.label}应用？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(app.label, style = MaterialTheme.typography.titleMedium)
                Text("${space.name} · 用户 ${space.id}", style = MaterialTheme.typography.labelLarge)
                Text(effect)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = enabled,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(action.label) }
        },
    )
}

internal enum class Graphic {
    SEARCH, CLOSE, CHEVRON, REFRESH, CHECK, LINK, ARROW_UP,
    APPS, GESTURE, SHORTCUTS, USAGE, INFO, REORDER,
    DEVELOPER, WIFI, BACK,
}

@Composable
internal fun Symbol(graphic: Graphic, label: String? = null, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val semantics = if (label == null) Modifier else Modifier.semantics { contentDescription = label }
    Canvas(Modifier.size(22.dp).then(semantics)) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            fun segment(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = 2f, cap = StrokeCap.Round)

            when (graphic) {
                Graphic.SEARCH -> {
                    drawCircle(color, 5.5f, Offset(10f, 10f), style = Stroke(2f))
                    segment(14f, 14f, 20f, 20f)
                }
                Graphic.CLOSE -> {
                    segment(6f, 6f, 18f, 18f)
                    segment(18f, 6f, 6f, 18f)
                }
                Graphic.CHEVRON -> {
                    segment(10f, 7f, 15f, 12f)
                    segment(15f, 12f, 10f, 17f)
                }
                Graphic.BACK -> {
                    segment(5f, 12f, 19f, 12f)
                    segment(5f, 12f, 11f, 6f)
                    segment(5f, 12f, 11f, 18f)
                }
                Graphic.REFRESH -> {
                    drawArc(color, -38f, 310f, false, Offset(5f, 5f), Size(14f, 14f), style = Stroke(2f, cap = StrokeCap.Round))
                    segment(19f, 3f, 19f, 8f)
                    segment(14f, 8f, 19f, 8f)
                }
                Graphic.CHECK -> {
                    segment(5f, 12f, 10f, 17f)
                    segment(10f, 17f, 19f, 7f)
                }
                Graphic.LINK -> {
                    drawRoundRect(color, Offset(2f, 7f), Size(11f, 10f), CornerRadius(5f), style = Stroke(2f))
                    drawRoundRect(color, Offset(11f, 7f), Size(11f, 10f), CornerRadius(5f), style = Stroke(2f))
                    segment(8f, 12f, 16f, 12f)
                }
                Graphic.ARROW_UP -> {
                    segment(12f, 19f, 12f, 5f)
                    segment(6f, 11f, 12f, 5f)
                    segment(12f, 5f, 18f, 11f)
                }
                Graphic.APPS -> {
                    for (x in listOf(4f, 14f)) {
                        for (y in listOf(4f, 14f)) {
                            drawRoundRect(color, Offset(x, y), Size(6f, 6f), CornerRadius(1.5f), style = Stroke(1.7f))
                        }
                    }
                }
                Graphic.GESTURE -> {
                    drawCircle(color, 5f, Offset(12f, 11f), style = Stroke(1.8f))
                    drawCircle(color, 1.6f, Offset(12f, 11f))
                    segment(12f, 17f, 12f, 21f)
                    segment(3f, 11f, 5f, 11f)
                    segment(19f, 11f, 21f, 11f)
                    segment(12f, 2f, 12f, 4f)
                }
                Graphic.SHORTCUTS -> {
                    segment(13f, 3f, 5f, 13f)
                    segment(5f, 13f, 11f, 13f)
                    segment(11f, 13f, 10f, 21f)
                    segment(10f, 21f, 19f, 11f)
                    segment(19f, 11f, 13f, 11f)
                    segment(13f, 11f, 13f, 3f)
                }
                Graphic.USAGE -> {
                    segment(4f, 20f, 20f, 20f)
                    segment(7f, 16f, 7f, 11f)
                    segment(12f, 16f, 12f, 6f)
                    segment(17f, 16f, 17f, 9f)
                }
                Graphic.INFO -> {
                    drawCircle(color, 8.5f, Offset(12f, 12f), style = Stroke(1.8f))
                    drawCircle(color, 1f, Offset(12f, 8f))
                    segment(12f, 11f, 12f, 16f)
                }
                Graphic.REORDER -> {
                    segment(5f, 9f, 19f, 9f)
                    segment(5f, 15f, 19f, 15f)
                }
                Graphic.DEVELOPER -> {
                    segment(7f, 8f, 3f, 12f)
                    segment(3f, 12f, 7f, 16f)
                    segment(14f, 5f, 10f, 19f)
                    segment(17f, 8f, 21f, 12f)
                    segment(21f, 12f, 17f, 16f)
                }
                Graphic.WIFI -> {
                    val stroke = Stroke(2f, cap = StrokeCap.Round)
                    drawArc(color, 220f, 100f, false, Offset(0f, 7f), Size(24f, 24f), style = stroke)
                    drawArc(color, 220f, 100f, false, Offset(4f, 11f), Size(16f, 16f), style = stroke)
                    drawArc(color, 220f, 100f, false, Offset(8f, 15f), Size(8f, 8f), style = stroke)
                    drawCircle(color, 1.25f, Offset(12f, 19f))
                }
            }
        }
    }
}
