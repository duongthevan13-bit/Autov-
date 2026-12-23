package com.autodraw.app.shizuku

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import kotlin.math.hypot
import kotlin.system.exitProcess

/** Chạy trong tiến trình do Shizuku tạo (quyền shell) nên được phép bơm sự kiện chạm. */
class InputUserService : IInputService.Stub() {

    @Volatile
    private var cancelCount = 0

    private val manager: Any by lazy {
        val cls = try {
            Class.forName("android.hardware.input.InputManagerGlobal") // Android 14+
        } catch (e: ClassNotFoundException) {
            Class.forName("android.hardware.input.InputManager")
        }
        cls.getDeclaredMethod("getInstance").invoke(null)!!
    }

    private val injectMethod by lazy {
        manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun cancel() {
        cancelCount++
    }

    /** [xy] = x0, y0, x1, y1…; một điểm = chạm. Trả về false nếu lỗi hoặc bị huỷ. */
    @Synchronized
    override fun gesture(xy: FloatArray, durationMs: Long): Boolean {
        val n = xy.size / 2
        if (n == 0) return false
        val startCount = cancelCount
        val down = SystemClock.uptimeMillis()
        var x = xy[0]
        var y = xy[1]
        var pressed = false
        return try {
            if (!inject(down, MotionEvent.ACTION_DOWN, x, y, WAIT)) return false
            pressed = true

            var total = 0f
            for (i in 1 until n) total += hypot(xy[2 * i] - xy[2 * i - 2], xy[2 * i + 1] - xy[2 * i - 1])

            var done = 0f
            for (i in 1 until n) {
                val ax = xy[2 * i - 2]
                val ay = xy[2 * i - 1]
                val bx = xy[2 * i]
                val by = xy[2 * i + 1]
                val len = hypot(bx - ax, by - ay)
                if (len <= 0f || total <= 0f) continue
                val begin = down + (durationMs * (done / total)).toLong()
                done += len
                val end = down + (durationMs * (done / total)).toLong()
                while (SystemClock.uptimeMillis() < end) {
                    if (cancelCount != startCount) return false
                    SystemClock.sleep(FRAME_MS)
                    val f = ((SystemClock.uptimeMillis() - begin).toFloat() / (end - begin).coerceAtLeast(1L))
                        .coerceIn(0f, 1f)
                    x = ax + (bx - ax) * f
                    y = ay + (by - ay) * f
                    inject(down, MotionEvent.ACTION_MOVE, x, y, ASYNC)
                }
                x = bx
                y = by
                inject(down, MotionEvent.ACTION_MOVE, x, y, ASYNC)
            }
            // Chạm một điểm: giữ đủ thời gian trước khi nhấc.
            val rest = down + durationMs - SystemClock.uptimeMillis()
            if (rest > 0) SystemClock.sleep(rest)
            cancelCount == startCount
        } catch (e: Throwable) {
            false
        } finally {
            // Luôn nhấc "ngón tay", kể cả khi bị huỷ giữa chừng.
            if (pressed) try {
                inject(down, MotionEvent.ACTION_UP, x, y, WAIT)
            } catch (_: Throwable) {
            }
        }
    }

    private fun inject(down: Long, action: Int, x: Float, y: Float, mode: Int): Boolean {
        val prop = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coord = MotionEvent.PointerCoords().also {
            it.x = x
            it.y = y
            it.pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            it.size = 1f
        }
        val event = MotionEvent.obtain(
            down, SystemClock.uptimeMillis(), action, 1, arrayOf(prop), arrayOf(coord),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        return try {
            injectMethod.invoke(manager, event, mode) as Boolean
        } finally {
            event.recycle()
        }
    }

    private companion object {
        const val ASYNC = 0
        const val WAIT = 2
        const val FRAME_MS = 8L
    }
}
