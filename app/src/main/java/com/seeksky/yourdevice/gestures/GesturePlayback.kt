package com.seeksky.yourdevice.gestures

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal class GesturePlayback(context: Context) {
    private val args = Shizuku.UserServiceArgs(ComponentName(context, GestureInputService::class.java))
        .processNameSuffix("gesture_input").daemon(false).version(2)
    private val connectionResult = CompletableDeferred<IGestureInput>()
    @Volatile private var input: IGestureInput? = null
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = IGestureInput.Stub.asInterface(binder)
            input = service
            connectionResult.complete(service)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            input = null
            connectionResult.completeExceptionally(IllegalStateException("Shizuku 输入服务已断开"))
        }
    }

    suspend fun connect() {
        check(Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { "请先启动 Shizuku 并授权 YourDevice" }
        Shizuku.bindUserService(args, connection)
        bound = true
        checkNotNull(withTimeoutOrNull(8_000) { connectionResult.await() }) { "连接 Shizuku 输入服务超时" }
    }

    suspend fun perform(step: GestureStep) {
        val remote = checkNotNull(input) { "Shizuku 输入服务已断开" }
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            remote.perform(step.action.inputCode, step.start.x, step.start.y, step.end.x, step.end.y, step.duration)
        }
    }

    suspend fun cancel() = withContext(Dispatchers.IO) { runCatching { input?.cancelGesture() } }

    fun close() {
        if (bound) runCatching { Shizuku.unbindUserService(args, connection, true) }
        bound = false
        input = null
    }
}
