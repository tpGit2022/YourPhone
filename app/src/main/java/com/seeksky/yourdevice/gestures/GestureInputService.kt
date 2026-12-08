package com.seeksky.yourdevice.gestures

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/** Instantiated by Shizuku in its shell process, using the same input service as ADB input. */
@Keep
class GestureInputService : IGestureInput.Stub() {
    private val active = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val input: (InputEvent) -> Unit by lazy {
        val managerClass = try {
            Class.forName("android.hardware.input.InputManagerGlobal")
        } catch (_: ClassNotFoundException) {
            Class.forName("android.hardware.input.InputManager")
        }
        val manager = managerClass.getMethod("getInstance").invoke(null)
        val inject = managerClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        val emit: (InputEvent) -> Unit = { event ->
            check(inject.invoke(manager, event, 2) == true) { "Android 拒绝输入事件" }
        }
        emit
    }

    override fun perform(action: Int, x: Int, y: Int, endX: Int, endY: Int, milliseconds: Int) {
        val kind = GestureAction.entries.firstOrNull { it.inputCode == action && it != GestureAction.WAIT }
            ?: throw IllegalArgumentException("未知的手势动作")
        require(milliseconds in kind.durationRange)
        check(active.compareAndSet(false, true)) { "已有动作正在执行" }
        try {
            if (cancelled.get()) return
            when (kind) {
                GestureAction.TAP -> touch(x, y, x, y, 0, cancelled)
                GestureAction.DOUBLE_TAP -> {
                    touch(x, y, x, y, 0, cancelled)
                    waitUntil(SystemClock.uptimeMillis() + milliseconds, cancelled)
                    if (!cancelled.get()) touch(x, y, x, y, 0, cancelled)
                }
                GestureAction.LONG_PRESS -> touch(x, y, x, y, milliseconds, cancelled)
                GestureAction.SWIPE -> touch(x, y, endX, endY, milliseconds, cancelled)
                GestureAction.HOME -> key(KeyEvent.KEYCODE_HOME)
                GestureAction.BACK -> key(KeyEvent.KEYCODE_BACK)
                GestureAction.WAIT -> error("等待由应用执行")
            }
        } finally {
            active.set(false)
        }
    }

    override fun cancelGesture() {
        // The service belongs to one run. Reject any input already queued behind a stop.
        cancelled.set(true)
    }

    override fun destroy() {
        cancelGesture()
        exitProcess(0)
    }

    private fun touch(x: Int, y: Int, endX: Int, endY: Int, duration: Int, cancelled: AtomicBoolean) {
        val downTime = SystemClock.uptimeMillis()
        var lastX = x.toFloat()
        var lastY = y.toFloat()
        fun send(action: Int) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, lastX, lastY, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                input(event)
            } finally {
                event.recycle()
            }
        }

        if (cancelled.get()) return
        send(MotionEvent.ACTION_DOWN)
        try {
            if (x == endX && y == endY) {
                waitUntil(downTime + duration, cancelled)
            } else {
                val endTime = downTime + duration
                var now = SystemClock.uptimeMillis()
                while (!cancelled.get() && now < endTime) {
                    val fraction = (now - downTime).toFloat() / duration
                    lastX = x + (endX - x) * fraction
                    lastY = y + (endY - y) * fraction
                    send(MotionEvent.ACTION_MOVE)
                    waitUntil(minOf(now + 16, endTime), cancelled)
                    now = SystemClock.uptimeMillis()
                }
                if (!cancelled.get()) {
                    lastX = endX.toFloat()
                    lastY = endY.toFloat()
                }
            }
        } finally {
            send(if (cancelled.get()) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
        }
    }

    private fun key(code: Int) {
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            input(KeyEvent(downTime, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
        }
    }

    private fun waitUntil(deadline: Long, cancelled: AtomicBoolean) {
        var remaining = deadline - SystemClock.uptimeMillis()
        while (remaining > 0 && !cancelled.get()) {
            SystemClock.sleep(minOf(remaining, 16))
            remaining = deadline - SystemClock.uptimeMillis()
        }
    }
}
