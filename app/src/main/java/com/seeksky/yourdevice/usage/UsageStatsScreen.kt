package com.seeksky.yourdevice.usage

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seeksky.yourdevice.AppsViewModel
import com.seeksky.yourdevice.ConnectionState
import com.seeksky.yourdevice.Graphic
import com.seeksky.yourdevice.PackageIcon
import com.seeksky.yourdevice.Symbol
import com.seeksky.yourdevice.tryOpenSettings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UsageStatsScreen(active: Boolean, viewModel: AppsViewModel, onOpenShizuku: () -> Unit) {
    val context = LocalContext.current
    val appsState by viewModel.state.collectAsStateWithLifecycle()
    val connection = appsState.connection
    var selectedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var screenTab by rememberSaveable { mutableStateOf(false) }
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    var showingBackgroundSettings by rememberSaveable { mutableStateOf(false) }
    var detailApp by rememberSaveable { mutableStateOf<UsageAppKey?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var handledRefresh by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }

    val today = LocalDate.now()
    val date = selectedDay?.let(LocalDate::ofEpochDay)?.coerceAtMost(today) ?: today
    val state by key(date, refresh) {
        produceState<UsageLoad>(UsageLoad.Loading, context, active, resumed, connection) {
            if (active && resumed) {
                value = readUsage(context.applicationContext, date, forceSync = refresh != handledRefresh)
                handledRefresh = refresh
            }
        }
    }
    val data = state as? UsageLoad.Ready

    fun selectDate(day: LocalDate) {
        selectedDay = if (day == today) null else day.toEpochDay()
        detailApp = null
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("使用统计", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                if (data != null && data.syncStatus != UsageSyncStatus.ACCESS_REQUIRED) {
                    TextButton(onClick = { showingBackgroundSettings = true }) { Text("后台归档") }
                }
                IconButton(onClick = { refresh++ }, enabled = state != UsageLoad.Loading) {
                    Symbol(Graphic.REFRESH, "刷新使用统计")
                }
            }

            if (data?.syncStatus == UsageSyncStatus.ACCESS_REQUIRED) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("开启「使用情况访问权限」后自动归档。", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        if (!context.tryOpenSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
                            Toast.makeText(context, "请在系统设置中搜索「使用情况访问权限」", Toast.LENGTH_LONG).show()
                        }
                    }) { Text("前往授权") }
                }
            }
            if (data != null) {
                val archiveNote = buildList {
                    data.lastArchivedTime?.let { add("最近归档 ${Instant.ofEpochMilli(it).atZone(data.zone).format(archiveTimeFormat)}") }
                    if (data.syncStatus == UsageSyncStatus.UNAVAILABLE) add("暂时无法同步")
                    val partial = if (screenTab) data.partialScreenDay else data.partialDay
                    if (partial) add("当天仅有部分记录")
                }.joinToString(" · ")
                if (archiveNote.isNotEmpty()) {
                    Text(
                        archiveNote, Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { selectDate(date.minusDays(1)) }) { Symbol(Graphic.BACK, "前一天") }
                TextButton(onClick = { pickingDate = true }) { Text(usageDate(date, today)) }
                IconButton(onClick = { selectDate(date.plusDays(1)) }, enabled = date < today) {
                    Symbol(Graphic.CHEVRON, "后一天")
                }
            }
            PrimaryTabRow(selectedTabIndex = if (screenTab) 1 else 0) {
                Tab(selected = !screenTab, onClick = { screenTab = false }, text = { Text("应用") })
                Tab(selected = screenTab, onClick = { screenTab = true }, text = { Text("屏幕") })
            }
            if (!screenTab && data?.cloneStatus == CloneUsageStatus.NEEDS_SHIZUKU) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("连接 Shizuku 后同步分身记录。", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (connection == ConnectionState.NEEDS_PERMISSION) {
                        TextButton(onClick = viewModel::requestPermission) { Text("授权") }
                    } else {
                        TextButton(onClick = onOpenShizuku) { Text("打开 Shizuku") }
                    }
                }
            } else if (!screenTab && data?.cloneStatus == CloneUsageStatus.UNAVAILABLE) {
                Text(
                    "分身记录暂时无法同步", Modifier.padding(start = 20.dp, top = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when (val day = state) {
                UsageLoad.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                UsageLoad.Unavailable -> UsageMessage("暂时无法读取本地归档", "请刷新后重试。")
                is UsageLoad.Ready -> key(date, screenTab) {
                    if (!day.hasHistory) UsageMessage("当天没有已归档的记录")
                    else if (screenTab) ScreenUsage(day)
                    else AppUsageList(day.apps) { detailApp = it }
                }
            }
        }
    }

    if (active && pickingDate) {
        UsageDatePicker(date, today, onDismiss = { pickingDate = false }) {
            selectDate(it)
            pickingDate = false
        }
    }
    if (active && showingBackgroundSettings) {
        val honor = Build.MANUFACTURER.equals("HONOR", ignoreCase = true)
        AlertDialog(
            onDismissRequest = { showingBackgroundSettings = false },
            title = { Text("后台归档") },
            text = {
                Text(
                    if (honor) {
                        "在「应用启动管理」找到 YourDevice，关闭自动管理，再允许自动启动、关联启动和后台活动。"
                    } else {
                        "在系统电池设置中允许 YourDevice 在后台运行。"
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val openedHonorSettings = honor && context.tryOpenSettings(
                        Intent("hihonor.intent.action.HSM_STARTUPAPP_MANAGER").setClassName(
                            "com.hihonor.systemmanager",
                            "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                        ),
                        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
                    )
                    if (!openedHonorSettings && !context.tryOpenSettings(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    ) {
                        Toast.makeText(context, "请在系统设置中搜索「应用启动管理」或「电池优化」", Toast.LENGTH_LONG).show()
                    }
                    showingBackgroundSettings = false
                }) { Text("打开设置") }
            },
            dismissButton = { TextButton(onClick = { showingBackgroundSettings = false }) { Text("取消") } },
        )
    }
    if (active && data != null) {
        data.apps.firstOrNull { it.key == detailApp }?.let { app ->
            AppUsageDetails(app, date, data.zone, onDismiss = { detailApp = null })
        }
    }
}

@Composable
private fun UsageMessage(title: String, message: String? = null) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun AppUsageList(apps: List<AppUsage>, onSelect: (UsageAppKey) -> Unit) {
    if (apps.isEmpty()) {
        UsageMessage("当天没有应用使用记录")
        return
    }
    LazyColumn(contentPadding = usageListPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(apps, key = { it.key }) { app ->
            Surface(
                onClick = { onSelect(app.key) },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PackageIcon(app.key.packageName, app.label)
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(usageCount(app), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(usageDuration(app.duration), style = MaterialTheme.typography.labelLarge)
                    Symbol(Graphic.CHEVRON)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppUsageDetails(app: AppUsage, date: LocalDate, zone: ZoneId, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(contentPadding = usageListPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PackageIcon(app.key.packageName, app.label)
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.titleLarge)
                        Text("累计 ${usageDuration(app.duration)} · ${usageCount(app)}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            items(app.intervals.asReversed()) { interval ->
                val start = usageTime(interval.start, zone)
                val end = if (interval.end == date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()) {
                    "24:00:00"
                } else {
                    usageTime(interval.end, zone)
                }
                UsageTimelineRow("$start – $end", usageDuration(interval.duration))
            }
        }
    }
}

private fun usageCount(app: AppUsage): String = app.spaceLabel?.let { "$it · 使用 ${app.intervals.size} 次" }
    ?: "使用 ${app.intervals.size} 次"

@Composable
private fun ScreenUsage(data: UsageLoad.Ready) {
    if (data.screenEvents.isEmpty() && data.screenDuration == 0L) {
        UsageMessage("当天没有屏幕事件记录")
        return
    }
    val unlocks = data.screenEvents.filter { it.kind == UsageEventKind.UNLOCKED }
    val hasScreenTime = data.screenDuration > 0L || data.screenEvents.any {
        it.kind == UsageEventKind.SCREEN_ON || it.kind == UsageEventKind.SCREEN_OFF
    }
    LazyColumn(contentPadding = usageListPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Surface(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScreenMetric("亮屏时长", if (hasScreenTime) usageDuration(data.screenDuration) else "—", Modifier.weight(1.25f))
                    ScreenMetric("解锁次数", "${unlocks.size} 次", Modifier.weight(1f))
                    ScreenMetric("最近解锁", unlocks.firstOrNull()?.let { usageTime(it.time, data.zone) } ?: "—", Modifier.weight(1f))
                }
            }
        }
        items(data.screenEvents) { event ->
            val label = when (event.kind) {
                UsageEventKind.SCREEN_ON -> "亮屏"
                UsageEventKind.SCREEN_OFF -> "熄屏"
                UsageEventKind.LOCKED -> "锁屏"
                UsageEventKind.UNLOCKED -> "解锁"
                else -> error("Expected a screen event")
            }
            UsageTimelineRow(label, usageTime(event.time, data.zone))
        }
    }
}

@Composable
private fun ScreenMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun UsageTimelineRow(label: String, value: String) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsageDatePicker(date: LocalDate, today: LocalDate, onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit) {
    val latest = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val allowed = remember(latest) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= latest
        }
    }
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = allowed,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { picker.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } },
                enabled = picker.selectedDateMillis != null,
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) { DatePicker(state = picker) }
}

private val usageListPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 24.dp)
private val usageTimeFormat = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val usageDateFormat = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)
private val usageYearDateFormat = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)
private val archiveTimeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

private fun usageDate(date: LocalDate, today: LocalDate): String = when {
    date == today -> "今天 · ${date.format(usageDateFormat)}"
    date.year == today.year -> date.format(usageDateFormat)
    else -> date.format(usageYearDateFormat)
}

private fun usageTime(time: Long, zone: ZoneId): String = Instant.ofEpochMilli(time).atZone(zone).format(usageTimeFormat)

private fun usageDuration(duration: Long): String = buildList {
    val seconds = duration / 1_000
    if (seconds >= 3_600) add("${seconds / 3_600} 小时")
    if (seconds / 60 % 60 > 0) add("${seconds / 60 % 60} 分")
    if (seconds % 60 > 0 || isEmpty()) add("${seconds % 60} 秒")
}.joinToString(" ")
