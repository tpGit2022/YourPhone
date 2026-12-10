package com.seeksky.yourdevice.usage

import android.annotation.SuppressLint
import android.app.usage.UsageEvents
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import androidx.annotation.Keep
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.SystemServiceHelper

private const val FIRST_EVENT = "first_event"
private const val TIMES = "times"
private const val KINDS = "kinds"
private const val PACKAGES = "packages"
private const val ACTIVITIES = "activities"

@Keep
class CloneUsageService : ICloneUsage.Stub() {
    override fun queryEvents(userId: Int, start: Long, end: Long): Bundle? = try {
        queryUserEvents(userId, start, end)?.let { history ->
            val batch = readUsageBatch(history, start, end)
            Bundle().apply {
                putLong(FIRST_EVENT, batch.firstEventTime ?: -1L)
                putLongArray(TIMES, batch.events.map { it.time }.toLongArray())
                putIntArray(KINDS, batch.events.map { it.kind.ordinal }.toIntArray())
                putStringArray(PACKAGES, batch.events.map { it.packageName }.toTypedArray())
                putStringArray(ACTIVITIES, batch.events.map { it.activity }.toTypedArray())
            }
        }
    } catch (error: InvocationTargetException) {
        if (error.targetException is SecurityException) throw SecurityException("Cross-user usage access denied")
        throw IllegalStateException("Cross-user usage query failed", error.targetException)
    } catch (_: ReflectiveOperationException) {
        throw UnsupportedOperationException("Cross-user usage query unavailable")
    }

    @SuppressLint("PrivateApi")
    private fun queryUserEvents(userId: Int, start: Long, end: Long): UsageEvents? {
        val binder = SystemServiceHelper.getSystemService(Context.USAGE_STATS_SERVICE) ?: return null
        val api = Class.forName("android.app.usage.IUsageStatsManager")
        val stub = Class.forName("android.app.usage.IUsageStatsManager\$Stub")
        val service = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val query = api.getMethod(
            "queryEventsForUser", Long::class.javaPrimitiveType, Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, String::class.java,
        )
        val callingPackage = if (Process.myUid() == Process.SYSTEM_UID) "android" else "com.android.shell"
        return query.invoke(service, start, end, userId, callingPackage) as? UsageEvents
    }

    override fun destroy() {
        exitProcess(0)
    }
}

internal suspend fun <T> withCloneUsageService(context: Context, read: suspend (ICloneUsage) -> T): T {
    val args = Shizuku.UserServiceArgs(ComponentName(context, CloneUsageService::class.java))
        .processNameSuffix("clone_usage").daemon(false).version(2)
    val service = CompletableDeferred<ICloneUsage>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(ICloneUsage.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service.completeExceptionally(IOException("Shizuku connection lost"))
        }
    }
    try {
        Shizuku.bindUserService(args, connection)
        val remote = withTimeoutOrNull(5_000) { service.await() } ?: throw IOException("Shizuku service timed out")
        return read(remote)
    } finally {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }
}

internal fun ICloneUsage.readBatch(userId: Int, start: Long, end: Long): UsageBatch? {
    val result = queryEvents(userId, start, end) ?: return null
    val first = result.getLong(FIRST_EVENT).takeIf { it >= 0 }
    val times = result.getLongArray(TIMES) ?: return null
    val kinds = result.getIntArray(KINDS) ?: return null
    val packages = result.getStringArray(PACKAGES) ?: return null
    val activities = result.getStringArray(ACTIVITIES) ?: return null
    return UsageBatch(first, times.indices.map { UsageEvent(times[it], UsageEventKind.entries[kinds[it]], packages[it], activities[it]) })
}
