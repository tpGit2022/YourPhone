package com.seeksky.yourdevice.wifi

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.net.wifi.WifiConfiguration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import androidx.annotation.Keep
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess
import rikka.shizuku.SystemServiceHelper

internal const val NETWORK_NAME = "name"
internal const val NETWORK_PASSWORD = "password"
internal const val NETWORK_OPEN = "open"

/** Uses the Wi-Fi service under the identity of the authorized Shizuku process. */
@Keep
class SavedWifiService : ISavedWifi.Stub() {
    @Suppress("DEPRECATION")
    override fun readNetworks(): List<Bundle> = try {
        wifiConfigurations().map { config ->
            val rawWep = config.wepKeys.orEmpty()
            val password = readableWifiPassword(config.preSharedKey)
                ?: readableWifiPassword(rawWep.getOrNull(config.wepTxKeyIndex))
                ?: rawWep.firstNotNullOfOrNull(::readableWifiPassword)
            val open = config.preSharedKey == null && rawWep.none { it != null } &&
                config.allowedKeyManagement.let { keys ->
                    keys.cardinality() == 1 && (keys[WifiConfiguration.KeyMgmt.NONE] || keys[WifiConfiguration.KeyMgmt.OWE])
                }
            Bundle().apply {
                putString(NETWORK_NAME, config.SSID?.removeSurrounding("\"").orEmpty())
                putString(NETWORK_PASSWORD, password)
                putBoolean(NETWORK_OPEN, open)
            }
        }
    } catch (failure: InvocationTargetException) {
        if (failure.targetException is SecurityException) throw SecurityException("Android 拒绝读取已保存的 Wi-Fi")
        throw IllegalStateException("系统 Wi-Fi 服务无法返回网络列表")
    } catch (_: ReflectiveOperationException) {
        throw UnsupportedOperationException("此系统不支持通过 Shizuku 读取已保存的 Wi-Fi")
    }

    @SuppressLint("PrivateApi")
    @Suppress("DEPRECATION")
    private fun wifiConfigurations(): List<WifiConfiguration> {
        val binder = SystemServiceHelper.getSystemService(Context.WIFI_SERVICE)
            ?: throw IllegalStateException("无法连接系统 Wi-Fi 服务")
        val stub = Class.forName("android.net.wifi.IWifiManager\$Stub")
        val manager = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val api = Class.forName("android.net.wifi.IWifiManager")
        val callingPackage = when (Process.myUid()) {
            0, 2000 -> "com.android.shell"
            1000 -> "android"
            else -> throw SecurityException("Shizuku 未以支持的身份启动")
        }

        val string = String::class.java
        val method = try {
            api.getMethod("getPrivilegedConfiguredNetworks", string, string, Bundle::class.java)
        } catch (_: NoSuchMethodException) {
            api.getMethod("getPrivilegedConfiguredNetworks", string, string)
        }
        val result = if (method.parameterCount == 3) {
            val extras = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Bundle().apply {
                    putParcelable(
                        "EXTRA_PARAM_KEY_ATTRIBUTION_SOURCE",
                        AttributionSource.Builder(Process.myUid()).setPackageName(callingPackage).build(),
                    )
                }
            } else {
                null
            }
            method.invoke(manager, callingPackage, null, extras)
        } else {
            method.invoke(manager, callingPackage, null)
        } ?: throw IllegalStateException("系统未返回已保存的 Wi-Fi 网络")
        val configs = result.javaClass.getMethod("getList").invoke(result) as? List<*>
            ?: throw IllegalStateException("无法读取系统返回的 Wi-Fi 网络列表")
        return configs.filterIsInstance<WifiConfiguration>()
    }

    override fun destroy() {
        exitProcess(0)
    }
}

private fun readableWifiPassword(value: String?): String? = value
    ?.takeUnless { it == "*" }
    ?.removeSurrounding("\"")
    ?.takeIf { it.isNotEmpty() }
