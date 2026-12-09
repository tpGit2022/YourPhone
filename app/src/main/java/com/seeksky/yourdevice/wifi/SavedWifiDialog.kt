package com.seeksky.yourdevice.wifi

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seeksky.yourdevice.ConnectionState
import com.seeksky.yourdevice.Graphic
import com.seeksky.yourdevice.Symbol
import com.seeksky.yourdevice.tryOpenSettings
import kotlinx.coroutines.CancellationException

private sealed interface SavedWifiState {
    data object Loading : SavedWifiState
    data class Ready(val networks: List<SavedWifi>) : SavedWifiState
    data class Failed(val message: String) : SavedWifiState
}

@Composable
internal fun SavedWifiDialog(
    connection: ConnectionState,
    onAuthorize: () -> Unit,
    onOpenShizuku: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val canRead = supported && connection == ConnectionState.READY
    var refresh by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf<SavedWifi?>(null) }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { revealed = null }
    }
    val state by produceState<SavedWifiState>(SavedWifiState.Loading, context, canRead, refresh) {
        value = SavedWifiState.Loading
        if (canRead) {
            value = try {
                SavedWifiState.Ready(readSavedWifi(context))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                SavedWifiState.Failed("系统拒绝读取已保存的 Wi-Fi，请检查 Shizuku 授权，或在系统 Wi-Fi 设置中查看。")
            } catch (_: UnsupportedOperationException) {
                SavedWifiState.Failed("此系统版本无法通过 Shizuku 读取已保存的 Wi-Fi。")
            } catch (_: Exception) {
                SavedWifiState.Failed("无法读取已保存的 Wi-Fi，请检查 Shizuku 连接后重试。")
            }
        }
    }

    fun openWifiSettings() {
        if (!context.tryOpenSettings(Intent(Settings.ACTION_WIFI_SETTINGS))) {
            Toast.makeText(context, "无法打开系统 Wi-Fi 设置", Toast.LENGTH_SHORT).show()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Surface(
            Modifier.widthIn(max = 620.dp).fillMaxWidth().fillMaxHeight(0.86f).padding(horizontal = 16.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Wi-Fi 密码查看", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    if (canRead) {
                        IconButton(onClick = {
                            revealed = null
                            refresh++
                        }, enabled = state != SavedWifiState.Loading) {
                            Symbol(Graphic.REFRESH, "刷新已保存的 Wi-Fi")
                        }
                    }
                    IconButton(onClick = onDismiss) { Symbol(Graphic.CLOSE, "关闭 Wi-Fi 密码查看") }
                }

                if (!canRead) {
                    val (message, action) = when {
                        !supported -> "此功能需要 Android 11 或更新版本。" to null
                        connection == ConnectionState.CHECKING -> "正在检查 Shizuku 连接…" to null
                        connection == ConnectionState.NEEDS_PERMISSION -> "授权后可查看手机已保存的 Wi-Fi。" to ("授权" to onAuthorize)
                        connection == ConnectionState.PERMISSION_BLOCKED -> "请在 Shizuku 的授权管理中允许 YourDevice。" to ("打开 Shizuku" to onOpenShizuku)
                        connection == ConnectionState.UNSUPPORTED -> "请更新到 Shizuku 11 或更新版本。" to ("打开 Shizuku" to onOpenShizuku)
                        else -> "请启动 Shizuku，然后返回此处。" to ("打开 Shizuku" to onOpenShizuku)
                    }
                    WifiMessage(message) {
                        action?.let { (label, callback) -> Button(onClick = callback) { Text(label) } }
                        TextButton(onClick = ::openWifiSettings) { Text("系统 Wi-Fi 设置") }
                    }
                } else {
                    when (val result = state) {
                        SavedWifiState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        is SavedWifiState.Failed -> WifiMessage(result.message) {
                            TextButton(onClick = ::openWifiSettings) { Text("系统 Wi-Fi 设置") }
                        }
                        is SavedWifiState.Ready -> if (result.networks.isEmpty()) {
                            WifiMessage("没有已保存的 Wi-Fi")
                        } else {
                            SavedWifiList(result.networks, revealed) { revealed = it }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WifiMessage(message: String, content: @Composable () -> Unit = {}) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        content()
    }
}

@Composable
private fun SavedWifiList(networks: List<SavedWifi>, revealed: SavedWifi?, onReveal: (SavedWifi?) -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(networks) { network ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(Modifier.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(network.name, Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium)
                        if (network.password != null) {
                            TextButton(onClick = { onReveal(if (revealed === network) null else network) }) {
                                Text(if (revealed === network) "隐藏密码" else "显示密码")
                            }
                        }
                    }
                    if (revealed === network && network.password != null) {
                        Text(network.password, Modifier.padding(bottom = 8.dp), fontFamily = FontFamily.Monospace)
                    } else if (network.password == null) {
                        Text(
                            if (network.open) "无需密码" else "系统未提供可显示的密码",
                            Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
