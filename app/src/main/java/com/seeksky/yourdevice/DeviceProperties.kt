package com.seeksky.yourdevice

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.annotation.Keep
import java.io.IOException
import kotlin.system.exitProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal data class DeviceProperty(val key: String, val title: String)

internal data class DevicePropertyGroup(val title: String, val properties: List<DeviceProperty>)

internal const val USB_CONFIG_PROPERTY = "sys.usb.config"

internal val devicePropertyGroups = listOf(
    DevicePropertyGroup("系统与硬件", listOf(
        DeviceProperty("ro.product.manufacturer", "厂商"),
        DeviceProperty("ro.product.model", "机型"),
        DeviceProperty("ro.product.device", "设备代号"),
        DeviceProperty("ro.build.version.release", "Android 版本"),
        DeviceProperty("ro.build.version.sdk", "Android API 级别"),
        DeviceProperty("ro.build.version.magic", "MagicOS 版本"),
        DeviceProperty("ro.build.display.id", "系统构建号"),
        DeviceProperty("ro.build.type", "系统构建类型"),
        DeviceProperty("ro.build.version.security_patch", "安全补丁级别"),
        DeviceProperty("ro.product.cpu.abilist", "支持的原生 ABI"),
        DeviceProperty("ro.soc.model", "SoC 型号"),
        DeviceProperty("ro.sf.lcd_density", "默认显示密度"),
        DeviceProperty("persist.sys.locale", "系统语言和地区"),
    )),
    DevicePropertyGroup("多用户与空间", listOf(
        DeviceProperty("fw.max_users", "最大支持用户数"),
        DeviceProperty("fw.show_multiuserui", "多用户界面标志"),
        DeviceProperty("ro.config.support_privacyspace", "隐私空间配置标志"),
        DeviceProperty("msc.config.support_clone_app", "应用分身配置标志"),
    )),
    DevicePropertyGroup("ADB、启动与安全", listOf(
        DeviceProperty("init.svc.adbd", "adbd 运行状态"),
        DeviceProperty("ro.adb.secure", "ADB 密钥鉴权"),
        DeviceProperty("ro.secure", "adbd 降权配置"),
        DeviceProperty("ro.debuggable", "系统构建调试标志"),
        DeviceProperty("service.adb.tcp.port", "传统 ADB TCP 端口"),
        DeviceProperty("persist.adb.tcp.port", "持久 ADB TCP 端口"),
        DeviceProperty("sys.usb.state", "当前 USB 功能"),
        DeviceProperty("sys.boot_completed", "系统启动完成标志"),
        DeviceProperty("ro.boot.verifiedbootstate", "Verified Boot 状态"),
        DeviceProperty("ro.boot.vbmeta.device_state", "引导加载程序状态"),
        DeviceProperty("ro.crypto.type", "加密类型"),
        DeviceProperty("ro.boot.slot_suffix", "当前启动槽位"),
    )),
)

private val propertyKeys = devicePropertyGroups.flatMap { group -> group.properties.map { it.key } }.toSet()
private val getpropCommand = listOf(
    "/system/bin/sh", "-c",
    """for key; do printf '%s=' "${'$'}key"; /system/bin/getprop "${'$'}key"; done""",
    "getprop",
)
private val serviceMutex = Mutex()

internal suspend fun readDeviceProperties(context: Context, shizukuReady: Boolean): Map<String, String> {
    if (shizukuReady) {
        try {
            val values = readPropertiesWithShizuku(context)
            if (values.isNotEmpty()) return values
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A disconnected or unauthorized Shizuku still allows app-visible properties.
        }
    }
    return withContext(Dispatchers.IO) {
        try {
            querySystemProperties()
        } catch (_: IOException) {
            emptyMap()
        }
    }
}

internal suspend fun readUsbConfiguration(): String? = withContext(Dispatchers.IO) {
    try {
        querySystemProperties(setOf(USB_CONFIG_PROPERTY))[USB_CONFIG_PROPERTY]
    } catch (_: IOException) {
        null
    }
}

private suspend fun readPropertiesWithShizuku(context: Context): Map<String, String> = serviceMutex.withLock {
    val args = Shizuku.UserServiceArgs(ComponentName(context, DevicePropertiesService::class.java))
        .processNameSuffix("device_properties").daemon(false).version(1)
    val service = CompletableDeferred<IDeviceProperties>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(IDeviceProperties.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service.completeExceptionally(IllegalStateException("Shizuku 属性读取服务已断开"))
        }
    }
    try {
        Shizuku.bindUserService(args, connection)
        val remote = withTimeoutOrNull(4_000) { service.await() } ?: return@withLock emptyMap()
        withContext(Dispatchers.IO) {
            val properties = remote.readProperties()
            propertyKeys.mapNotNull { key -> properties.getString(key)?.let { key to it } }.toMap()
        }
    } finally {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }
}

private fun querySystemProperties(keys: Set<String> = propertyKeys): Map<String, String> {
    val process = ProcessBuilder(getpropCommand + keys).redirectErrorStream(true).start()
    try {
        val properties = process.inputStream.bufferedReader().useLines { lines ->
            buildMap {
                for (line in lines) {
                    val key = line.substringBefore('=')
                    val value = line.substringAfter('=', "")
                    if (key in keys && value.isNotEmpty()) put(key, value)
                }
            }
        }
        if (process.waitFor() != 0) throw IOException("无法读取 Android 系统属性")
        return properties
    } finally {
        process.destroy()
    }
}

/** Reads only the properties displayed on the About this device screen. */
@Keep
class DevicePropertiesService : IDeviceProperties.Stub() {
    override fun readProperties(): Bundle = Bundle().apply {
        querySystemProperties().forEach { (key, value) -> putString(key, value) }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
