package com.seeksky.yourdevice

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun BackgroundRunSetting() {
    val context = LocalContext.current
    val preferences = remember(context) { BackgroundRunService.preferences(context) }
    val enabled by produceState(preferences.getBoolean(BackgroundRunService.ENABLED, false), preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            value = preferences.getBoolean(BackgroundRunService.ENABLED, false)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        value = preferences.getBoolean(BackgroundRunService.ENABLED, false)
        awaitDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var notificationVisible by remember(context) { mutableStateOf(BackgroundRunService.canShowNotification(context)) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationVisible = BackgroundRunService.canShowNotification(context)
    }
    LifecycleResumeEffect(context) {
        notificationVisible = BackgroundRunService.canShowNotification(context)
        onPauseOrDispose {}
    }

    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(value = enabled, role = Role.Switch) { checked ->
                        BackgroundRunService.setEnabled(context, checked)
                        if (checked && Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("后台运行", style = MaterialTheme.typography.titleMedium)
                    Text("离开应用后继续运行，可在通知栏停止。", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = enabled, onCheckedChange = null)
            }
            if (enabled && !notificationVisible) {
                TextButton(
                    onClick = {
                        val appSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                            val channelSettings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .putExtra(Settings.EXTRA_CHANNEL_ID, BackgroundRunService.CHANNEL)
                            context.tryOpenSettings(channelSettings, appSettings)
                        } else {
                            context.tryOpenSettings(appSettings)
                        }
                    },
                    modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
                ) { Text("开启后台运行通知") }
            }
        }
    }
}
