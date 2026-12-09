package com.seeksky.yourdevice.wifi

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal class SavedWifi(val name: String, val password: String?, val open: Boolean)

internal suspend fun readSavedWifi(context: Context): List<SavedWifi> {
    val args = Shizuku.UserServiceArgs(ComponentName(context, SavedWifiService::class.java))
        .processNameSuffix("saved_wifi").daemon(false).version(1)
    val service = CompletableDeferred<ISavedWifi>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(ISavedWifi.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service.completeExceptionally(IllegalStateException("Shizuku 已断开"))
        }
    }
    try {
        Shizuku.bindUserService(args, connection)
        val remote = withTimeoutOrNull(5_000) { service.await() }
            ?: throw IllegalStateException("连接 Shizuku 超时")
        return withContext(Dispatchers.IO) {
            remote.readNetworks().map { network ->
                SavedWifi(
                    network.getString(NETWORK_NAME).orEmpty().ifEmpty { "未命名网络" },
                    network.getString(NETWORK_PASSWORD),
                    network.getBoolean(NETWORK_OPEN),
                )
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    } finally {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }
}
