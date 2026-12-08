package com.seeksky.yourdevice

import android.content.Context
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import java.io.IOException
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class DeviceApp(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val isEnabled: Boolean,
)

internal class DevicePackages(context: Context) {
    private val packageManager = context.packageManager
    private val userManager = context.getSystemService(UserManager::class.java)
    private val commands = PackageCommands { ShizukuShell.execute("package", it) }
    private val lock = Mutex()
    val currentSpaceId: Int = Process.myUid() / PER_USER_UID_RANGE

    suspend fun readSpaces(): List<DeviceSpace> = withContext(Dispatchers.IO) {
        lock.withLock {
            val spaces = querySpaces()
            val clones = runCatching { readCloneParents() }.getOrDefault(emptyMap())
            spaces.map { it.copy(cloneParentId = clones[it.id]) }
        }
    }

    suspend fun readApps(space: DeviceSpace): List<DeviceApp> = withContext(Dispatchers.IO) {
        lock.withLock {
            val installed = commands.list(space.id)
            if (installed.isEmpty()) return@withLock emptyList()
            val system = commands.list(space.id, "-s")
            val disabled = commands.list(space.id, "-d")
            val availableLabels = packageManager.getInstalledApplications(0).associateBy { it.packageName }
            val collator = Collator.getInstance()

            installed.map { name ->
                val label = availableLabels[name]?.let { info ->
                    runCatching { info.loadLabel(packageManager).toString() }.getOrNull()
                }
                DeviceApp(name, label?.takeIf { it.isNotBlank() } ?: name, name in system, name !in disabled)
            }.sortedWith { first, second ->
                val labelOrder = collator.compare(first.label, second.label)
                if (labelOrder != 0) labelOrder else first.packageName.compareTo(second.packageName)
            }
        }
    }

    suspend fun change(space: DeviceSpace, name: String, action: PackageAction) = withContext(Dispatchers.IO) {
        lock.withLock {
            verifySpaces(space)
            commands.change(space.id, name, action)
        }
    }

    suspend fun openAppSettings(space: DeviceSpace, name: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            verifySpaces(space)
            if (name !in commands.list(space.id, match = name)) {
                throw IOException("该应用已从目标空间移除，或系统当前无法读取它")
            }
            val result = ShizukuShell.execute(
                "activity",
                listOf(
                    "start-activity", "-W", "--user", space.id.toString(),
                    "-a", Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "-d", "package:$name",
                ),
            )
            result.failure()?.let { throw IOException(it) }
            if (result.output.lineSequence().none { it.trim() == "Status: ok" }) {
                val detail = result.output.ifBlank { "系统未确认应用详情页已打开" }
                throw IOException(detail)
            }
        }
    }

    suspend fun installClone(source: DeviceSpace, target: DeviceSpace, name: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            verifySpaces(source, target)
            if (source.id != 0 || readCloneParents()[target.id] != source.id) {
                throw IOException("系统未确认该空间属于机主的应用分身，请刷新后重试")
            }
            commands.installExisting(source.id, target.id, name)
        }
    }

    private fun readCloneParents(): Map<Int, Int> {
        val result = ShizukuShell.execute("user", listOf("list", "-v"))
        result.failure()?.let { throw IOException(it) }
        return parseCloneParents(result.output)
    }

    private fun verifySpaces(vararg spaces: DeviceSpace) {
        val currentSpaces = querySpaces().associateBy { it.id }
        for (space in spaces) {
            val current = currentSpaces[space.id]
            if (current == null || current.name != space.name || (space.serial != null && current.serial != space.serial)) {
                throw IOException("目标空间已变化，请刷新后重新选择")
            }
        }
    }

    private fun querySpaces(): List<DeviceSpace> = commands.spaces().map { space ->
        val serial = runCatching {
            userManager?.getSerialNumberForUser(UserHandle.getUserHandleForUid(space.id * PER_USER_UID_RANGE))
                ?.takeIf { it >= 0 }
        }.getOrNull()
        space.copy(serial = serial)
    }
}
