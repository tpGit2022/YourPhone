package com.seeksky.yourdevice

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seeksky.yourdevice.gestures.GestureScriptsScreen
import com.seeksky.yourdevice.usage.UsageStatsScreen
import com.seeksky.yourdevice.wifi.SavedWifiDialog
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class DevicePage(val title: String, val icon: Graphic) {
    APPS("应用管理", Graphic.APPS),
    GESTURES("模拟点击", Graphic.GESTURE),
    SHORTCUTS("快捷入口", Graphic.SHORTCUTS),
    RESERVED("使用统计", Graphic.USAGE), // Keep the stored navigation ID from the placeholder page.
    ABOUT("关于", Graphic.INFO),
}

@Composable
internal fun DeviceNavigation(viewModel: AppsViewModel, onOpenShizuku: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("navigation", Context.MODE_PRIVATE) }
    val versionName = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    var pages by remember(preferences) {
        val storedIds = preferences.getString("order", "").orEmpty().split(',')
        val storedPages = storedIds.mapNotNull { id -> DevicePage.entries.firstOrNull { it.name == id } }
        mutableStateOf((storedPages + DevicePage.entries).distinct())
    }
    val pager = rememberPagerState(initialPage = pages.indexOf(DevicePage.APPS)) { pages.size }
    val pageState = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var editingOrder by rememberSaveable { mutableStateOf(false) }
    var showingDeviceInfo by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(pager.settledPage) { focus.clearFocus() }

    if (showingDeviceInfo) {
        val state by viewModel.state.collectAsStateWithLifecycle()
        DeviceInfoScreen(state.connection == ConnectionState.READY) { showingDeviceInfo = false }
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                pages.forEachIndexed { index, page ->
                    val selected = pager.currentPage == index
                    key(page) {
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                focus.clearFocus()
                                scope.launch { pager.animateScrollToPage(index) }
                            },
                            icon = {
                                val colors = MaterialTheme.colorScheme
                                Symbol(page.icon, color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
                            },
                            label = { Text(page.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        )
                    }
                }
            }
        },
    ) { insets ->
        pageState.SaveableStateProvider("pages") {
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
                key = { pages[it].name },
                userScrollEnabled = !editingOrder,
                verticalAlignment = Alignment.Top,
            ) { index ->
                when (pages[index]) {
                    DevicePage.APPS -> AppsScreen(viewModel, active = index == pager.settledPage, onOpenShizuku)
                    DevicePage.GESTURES -> GestureScriptsScreen(viewModel, onOpenShizuku)
                    DevicePage.SHORTCUTS -> SettingsShortcutsPage(viewModel, onOpenShizuku)
                    DevicePage.RESERVED -> UsageStatsScreen(index == pager.settledPage, viewModel, onOpenShizuku)
                    DevicePage.ABOUT -> SectionPage(DevicePage.ABOUT) {
                        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Row(
                                Modifier.fillMaxWidth().padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Image(painterResource(R.drawable.ic_launcher), contentDescription = null, Modifier.size(40.dp))
                                Column {
                                    Text("YourDevice", style = MaterialTheme.typography.titleLarge)
                                    versionName?.let { Text("版本 $it", style = MaterialTheme.typography.bodyMedium) }
                                }
                            }
                        }
                        BackgroundRunSetting()
                        SectionAction("关于本机", Graphic.INFO) { showingDeviceInfo = true }
                        SectionAction("导航排序", Graphic.REORDER) { editingOrder = true }
                    }
                }
            }
        }
    }

    if (editingOrder) {
        NavigationOrderSheet(pages, onDismiss = { editingOrder = false }) { order ->
            val selectedPage = pages[pager.settledPage]
            pages = order
            pager.requestScrollToPage(order.indexOf(selectedPage))
            preferences.edit { putString("order", order.joinToString(",") { it.name }) }
            editingOrder = false
        }
    }
}

@Composable
private fun SettingsShortcutsPage(viewModel: AppsViewModel, onOpenShizuku: () -> Unit) {
    val context = LocalContext.current
    var showingSavedWifi by rememberSaveable { mutableStateOf(false) }
    SectionPage(DevicePage.SHORTCUTS) {
        SectionAction("开发者选项", Graphic.DEVELOPER) {
            if (!context.tryOpenSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) {
                Toast.makeText(context, "无法打开开发者选项", Toast.LENGTH_SHORT).show()
            }
        }
        SectionAction("个人热点", Graphic.WIFI) { context.openHotspotSettings() }
        UsbTetheringShortcut()
        SectionAction("Wi-Fi 密码查看", Graphic.WIFI) { showingSavedWifi = true }
    }
    if (showingSavedWifi) {
        val state by viewModel.state.collectAsStateWithLifecycle()
        SavedWifiDialog(state.connection, viewModel::requestPermission, onOpenShizuku) { showingSavedWifi = false }
    }
}

@Composable
private fun UsbTetheringShortcut() {
    val context = LocalContext.current
    val usbState by produceState<Intent?>(null, context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                value = intent
            }
        }
        value = ContextCompat.registerReceiver(
            context, receiver, IntentFilter("android.hardware.usb.action.USB_STATE"), ContextCompat.RECEIVER_EXPORTED,
        )
        awaitDispose { context.unregisterReceiver(receiver) }
    }
    val config by produceState<String?>(null, usbState) {
        value = readUsbConfiguration()
    }

    SectionAction("USB 共享网络", Graphic.LINK, supportingContent = {
        val colors = MaterialTheme.colorScheme
        val typography = MaterialTheme.typography
        Text(USB_CONFIG_PROPERTY, style = typography.labelMedium, color = colors.onSurfaceVariant)
        Text(config ?: "未读取到", style = typography.bodyMedium)
        if (usbState?.getBooleanExtra("connected", false) == false) {
            Text("连接 USB 数据线后可在系统设置开启", style = typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }) {
        if (!context.tryOpenSettings(tetherSettingsIntent(), Intent(Settings.ACTION_WIRELESS_SETTINGS))) {
            Toast.makeText(context, "无法打开 USB 共享网络设置", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun tetherSettingsIntent() = Intent(Intent.ACTION_MAIN).setClassName(
    "com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity",
)

private fun Context.openHotspotSettings() {
    val settingsPackage = "com.android.settings"
    val isHonor = Build.MANUFACTURER.equals("HONOR", ignoreCase = true)
    val deviceHotspot = if (isHonor) {
        Intent("com.hihonor.intent.action.WIFI_TETHER_SETTINGS").setPackage(settingsPackage)
    } else {
        Intent(Intent.ACTION_MAIN).setClassName(settingsPackage, "com.android.settings.Settings\$WifiTetherSettingsActivity")
    }
    val wifiApSettings = Intent("android.settings.WIFI_AP_SETTINGS").setPackage(settingsPackage)
    if (tryOpenSettings(deviceHotspot, wifiApSettings)) return

    // On Honor, the mobile network page contains the Personal Hotspot entry.
    val networkSettings = if (isHonor) {
        Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS).setPackage(settingsPackage)
    } else {
        tetherSettingsIntent()
    }
    val message = if (tryOpenSettings(networkSettings, Intent(Settings.ACTION_WIRELESS_SETTINGS))) {
        "请在系统设置中选择个人热点"
    } else {
        "无法打开个人热点设置"
    }
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

internal fun Context.tryOpenSettings(vararg intents: Intent): Boolean {
    for (intent in intents) {
        try {
            startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // The ROM may omit this settings entry.
        } catch (_: SecurityException) {
            // Some ROMs restrict this entry to system apps.
        }
    }
    return false
}

@Composable
private fun SectionAction(
    title: String,
    icon: Graphic,
    supportingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                supportingContent?.invoke()
            }
            Symbol(Graphic.CHEVRON)
        }
    }
}

@Composable
private fun SectionPage(page: DevicePage, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("YourDevice", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(page.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NavigationOrderSheet(
    pages: List<DevicePage>,
    onDismiss: () -> Unit,
    onSave: (List<DevicePage>) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf<List<DevicePage>>(ArrayList(pages)) }
    var dragging by remember { mutableStateOf<DevicePage?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowHeight = 54.dp
    val gap = 6.dp
    val rowStep = with(LocalDensity.current) { (rowHeight + gap).toPx() }

    fun move(from: Int, to: Int) {
        draft = ArrayList(draft).apply { add(to, removeAt(from)) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("导航排序", style = MaterialTheme.typography.headlineSmall)
            Text("长按右侧手柄并拖动。此顺序同时用于底部导航和左右滑动。", style = MaterialTheme.typography.bodyMedium)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                draft.forEachIndexed { position, page ->
                    key(page) {
                        val isDragging = dragging == page
                        Surface(
                            modifier = Modifier.fillMaxWidth().height(rowHeight).zIndex(if (isDragging) 1f else 0f)
                                .offset { IntOffset(0, if (isDragging) dragOffset.roundToInt() else 0) }
                                .semantics {
                                    customActions = buildList {
                                        if (position > 0) {
                                            add(CustomAccessibilityAction("上移") {
                                                move(position, position - 1)
                                                true
                                            })
                                        }
                                        if (position < draft.lastIndex) {
                                            add(CustomAccessibilityAction("下移") {
                                                move(position, position + 1)
                                                true
                                            })
                                        }
                                    }
                                },
                            shape = MaterialTheme.shapes.medium,
                            color = if (isDragging) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shadowElevation = if (isDragging) 4.dp else 0.dp,
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Symbol(page.icon)
                                Text(page.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Box(
                                    Modifier.size(48.dp).pointerInput(page, rowStep) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                dragging = page
                                                dragOffset = 0f
                                            },
                                            onDragEnd = {
                                                dragging = null
                                                dragOffset = 0f
                                            },
                                            onDragCancel = {
                                                dragging = null
                                                dragOffset = 0f
                                            },
                                        ) { change, amount ->
                                            change.consume()
                                            val from = draft.indexOf(page)
                                            val distance = (dragOffset + amount.y)
                                                .coerceIn(-from * rowStep, (draft.lastIndex - from) * rowStep)
                                            val to = from + (distance / rowStep).roundToInt()
                                            if (to != from) move(from, to)
                                            dragOffset = distance - (to - from) * rowStep
                                        }
                                    },
                                    contentAlignment = Alignment.Center,
                                ) { Symbol(Graphic.REORDER, "拖动${page.title}") }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Button(onClick = { onSave(draft) }, enabled = dragging == null) { Text("保存") }
            }
        }
    }
}
