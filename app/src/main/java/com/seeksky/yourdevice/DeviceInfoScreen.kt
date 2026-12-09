package com.seeksky.yourdevice

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private data class DeviceInfoState(
    val values: Map<String, String> = emptyMap(),
    val loading: Boolean = true,
)

@Composable
internal fun DeviceInfoScreen(shizukuReady: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var refreshCount by remember { mutableIntStateOf(0) }
    val state by produceState(DeviceInfoState(), refreshCount, shizukuReady) {
        value = value.copy(loading = true)
        value = DeviceInfoState(readDeviceProperties(context, shizukuReady), loading = false)
    }

    BackHandler(onBack = onBack)
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Symbol(Graphic.BACK, "返回") }
                    Text(
                        "关于本机", Modifier.weight(1f).padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(onClick = { refreshCount++ }, enabled = !state.loading) {
                        Symbol(Graphic.REFRESH, "刷新本机信息")
                    }
                }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (state.values.isNotEmpty()) {
                        items(devicePropertyGroups, key = { it.title }) { group ->
                            PropertyGroupCard(group, state.values)
                        }
                    } else if (!state.loading) {
                        item {
                            Text("无法读取本机属性，请刷新重试", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PropertyGroupCard(group: DevicePropertyGroup, values: Map<String, String>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(group.title, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxWidth()) {
                group.properties.forEachIndexed { index, property ->
                    if (index > 0) {
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(property.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text(
                                values[property.key] ?: "未读取到", Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End,
                            )
                        }
                        Text(
                            property.key, Modifier.padding(top = 2.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
