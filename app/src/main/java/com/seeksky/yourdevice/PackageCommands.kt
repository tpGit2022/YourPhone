package com.seeksky.yourdevice

import java.io.IOException

internal data class CommandResult(val exitCode: Int, val output: String)

internal data class DeviceSpace(
    val id: Int,
    val name: String,
    val serial: Long? = null,
    val cloneParentId: Int? = null,
)

internal enum class PackageAction(val label: String, val command: String) {
    ENABLE("启用", "enable"),
    DISABLE("禁用", "disable-user"),
    UNINSTALL("卸载", "uninstall"),
    CLEAR("清除数据", "clear"),
}

internal const val PER_USER_UID_RANGE = 100_000
private val userLine = Regex("""^\s*UserInfo\{(\d+):(.*):[0-9a-fA-F]+\}.*$""")
private val verboseUserLine = Regex("""^\s*\d+:\s+id=(\d+),.*,\s+type=([^,]+),\s+flags=([^\s(]+).*?\(parentId=(\d+)\).*$""")
private val packageId = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")

internal class PackageCommands(private val execute: (List<String>) -> CommandResult) {
    fun spaces(): List<DeviceSpace> {
        val output = executeQuery(listOf("list", "users"))
        val spaces = output.lineSequence().mapNotNull { line ->
            val match = userLine.matchEntire(line) ?: return@mapNotNull null
            val id = match.groupValues[1].toIntOrNull()?.takeIf { it <= Int.MAX_VALUE / PER_USER_UID_RANGE }
                ?: return@mapNotNull null
            DeviceSpace(id, match.groupValues[2].ifBlank { "空间 $id" })
        }.distinctBy { it.id }.sortedBy { it.id }.toList()
        if (spaces.isEmpty()) throw IOException("系统没有返回可识别的用户列表\n$output".trimEnd())
        return spaces
    }

    fun list(userId: Int, flag: String? = null, match: String? = null): Set<String> {
        require(userId >= 0)
        val args = buildList {
            addAll(listOf("list", "packages", "--user", userId.toString()))
            flag?.let { add(it) }
            match?.let { add(it) }
        }
        val output = executeQuery(args)
        return output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            val name = line.removePrefix("package:")
            if (name == line || !packageId.matches(name)) {
                throw IOException("系统返回了无法识别的应用列表\n$line")
            }
            name
        }.toSet()
    }

    fun change(userId: Int, name: String, action: PackageAction) {
        require(userId >= 0 && packageId.matches(name))
        if (name !in list(userId, match = name)) {
            throw IOException("该应用已从目标空间移除，或系统当前无法读取它")
        }
        val result = execute(listOf(action.command, "--user", userId.toString(), name))
        val failure = result.failure()
        if (failure != null) throw IOException(failure)

        val confirmed = try {
            when (action) {
                PackageAction.CLEAR -> result.output.lineSequence().any { it.trim() == "Success" }
                PackageAction.UNINSTALL -> name !in list(userId, match = name)
                PackageAction.DISABLE -> name in list(userId, "-d", name)
                PackageAction.ENABLE -> name in list(userId, "-e", name)
            }
        } catch (failure: Exception) {
            throw IOException("${action.label}已提交，但无法核实结果\n${failure.message.orEmpty()}", failure)
        }
        if (!confirmed) {
            val details = result.output.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
            throw IOException("系统未确认${action.label}成功。$details")
        }
    }

    /** Returns false when the target already has the installed package. */
    fun installExisting(sourceId: Int, targetId: Int, name: String): Boolean {
        require(sourceId >= 0 && targetId >= 0 && sourceId != targetId && packageId.matches(name))
        if (name !in list(sourceId, match = name)) {
            throw IOException("机主空间中找不到该应用，请刷新后重试")
        }
        if (name in list(targetId, match = name)) return false

        val result = execute(listOf("install-existing", "--user", targetId.toString(), name))
        result.failure()?.let { throw IOException(it) }
        val installed = try {
            name in list(targetId, match = name)
        } catch (failure: IOException) {
            throw IOException("安装已提交，无法核实分身空间的安装状态\n${failure.message.orEmpty()}", failure)
        }
        if (!installed) {
            throw IOException("系统未确认分身安装成功\n${result.output}".trimEnd())
        }
        return true
    }

    private fun executeQuery(args: List<String>): String {
        val result = execute(args)
        val failure = result.failure()
        if (failure != null) throw IOException(failure)
        return result.output
    }
}

internal fun parseCloneParents(output: String): Map<Int, Int> = output.lineSequence().mapNotNull { line ->
    val match = verboseUserLine.matchEntire(line) ?: return@mapNotNull null
    val (id, type, flags, parent) = match.destructured
    if (!type.endsWith(".CLONE") && "CLONED_PROFILE" !in flags.split('|')) return@mapNotNull null
    val userId = id.toIntOrNull() ?: return@mapNotNull null
    val parentId = parent.toIntOrNull() ?: return@mapNotNull null
    userId to parentId
}.toMap()

internal fun CommandResult.failure(): String? {
    val hasError = output.lineSequence().any { line ->
        val text = line.trimStart()
        text.startsWith("Error:", ignoreCase = true) ||
            text.startsWith("Failure", ignoreCase = true) ||
            text.startsWith("Exception occurred", ignoreCase = true) ||
            text.startsWith("SecurityException", ignoreCase = true) ||
            text.startsWith("Permission Denial:", ignoreCase = true)
    }
    return if (exitCode != 0 || hasError) output.ifBlank { "系统服务返回失败（$exitCode）" } else null
}
