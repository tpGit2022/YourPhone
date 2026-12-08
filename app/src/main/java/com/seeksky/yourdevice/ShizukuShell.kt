package com.seeksky.yourdevice

import android.os.Bundle
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** Sends shell commands to Android system services through Shizuku. */
internal object ShizukuShell {
    private const val SHELL_COMMAND_TRANSACTION = 0x5f434d44
    private const val COMMAND_TIMEOUT_SECONDS = 30L
    private const val MAX_OUTPUT_CHARS = 4 * 1024 * 1024

    private val workers = Executors.newFixedThreadPool(4) { task ->
        Thread(task, "shizuku-shell").apply { isDaemon = true }
    }

    fun execute(serviceName: String, args: List<String>): CommandResult {
        val service = SystemServiceHelper.getSystemService(serviceName)
            ?: throw IOException("无法连接 Android 系统服务（$serviceName）")
        val binder = ShizukuBinderWrapper(service)
        val status = CompletableFuture<Int>()
        val receiver = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                status.complete(resultCode)
            }
        }

        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        val reader = ParcelFileDescriptor.AutoCloseInputStream(readEnd).bufferedReader()
        val output = workers.submit<String> {
            val buffer = CharArray(8192)
            val text = StringBuilder()
            var count = reader.read(buffer)
            while (count >= 0) {
                if (text.length + count > MAX_OUTPUT_CHARS) {
                    readEnd.close()
                    throw IOException("系统服务返回的内容超过大小限制")
                }
                text.append(buffer, 0, count)
                count = reader.read(buffer)
            }
            text.toString().trim()
        }
        val command = workers.submit {
            writeEnd.use { out ->
                ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                    val request = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        request.writeFileDescriptor(input.fileDescriptor)
                        request.writeFileDescriptor(out.fileDescriptor)
                        request.writeFileDescriptor(out.fileDescriptor)
                        request.writeStringArray(args.toTypedArray())
                        request.writeStrongBinder(null) // ShellCallback
                        receiver.writeToParcel(request, 0)
                        binder.transact(SHELL_COMMAND_TRANSACTION, request, reply, 0)
                        reply.readException()
                    } finally {
                        reply.recycle()
                        request.recycle()
                    }
                }
            }
        }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(COMMAND_TIMEOUT_SECONDS)
        fun remaining() = (deadline - System.nanoTime()).coerceAtLeast(0)
        try {
            command.get(remaining(), TimeUnit.NANOSECONDS)
            val text = output.get(remaining(), TimeUnit.NANOSECONDS)
            return CommandResult(status.get(remaining(), TimeUnit.NANOSECONDS), text)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } catch (failure: TimeoutException) {
            throw IOException("系统服务响应超时，请返回后确认操作结果", failure)
        } finally {
            command.cancel(true)
            output.cancel(true)
            runCatching { readEnd.close() }
            runCatching { writeEnd.close() }
        }
    }
}
