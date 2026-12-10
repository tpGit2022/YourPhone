package com.seeksky.yourdevice

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.seeksky.yourdevice.usage.syncUsageHistory
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: AppsViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel = ViewModelProvider(this)[AppsViewModel::class.java]
        setContent {
            YourDeviceTheme {
                DeviceNavigation(viewModel, onOpenShizuku = ::openShizuku)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BackgroundRunService.restore(this)
        viewModel.checkConnection()
        lifecycleScope.launch { syncUsageHistory(applicationContext) }
    }

    private fun openShizuku() {
        val manager = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        val guide = Intent(Intent.ACTION_VIEW, "https://shizuku.rikka.app/zh-hans/guide/setup/".toUri())
        try {
            startActivity(manager ?: guide)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "无法打开 Shizuku，请在手机上安装并启动服务", Toast.LENGTH_LONG).show()
        }
    }
}
