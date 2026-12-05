package com.autodraw.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.os.Handler
import android.os.Looper

/** Một bước thao tác tự động. Toạ độ tính bằng pixel màn hình. */
sealed class Step {
    data class Tap(val x: Float, val y: Float) : Step()
    data class Stroke(val points: List<PointF>, val durationMs: Long) : Step()
    data class Wait(val ms: Long) : Step()
}

/**
 * Chạy tuần tự danh sách [Step] bằng dispatchGesture. Hỗ trợ tạm dừng / tiếp tục / dừng khẩn cấp.
 * Mọi hàm phải gọi trên main thread.
 */
class GestureRunner(private val service: AccessibilityService) {

    enum class State { IDLE, RUNNING, PAUSED }

    var state: State = State.IDLE
        private set
    var onStateChanged: ((State) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Step>()
    private var inFlight = false
    private var generation = 0
    private var retries = 0

    fun start(steps: List<Step>) {
        generation++
        queue.clear()
        queue.addAll(steps)
        retries = 0
        setState(State.RUNNING)
        next()
    }

    fun pause() {
        if (state == State.RUNNING) setState(State.PAUSED)
    }

    fun resume() {
        if (state == State.PAUSED) {
            setState(State.RUNNING)
            next()
        }
    }

    /** Dừng khẩn cấp: xoá hàng đợi, bỏ qua kết quả của cử chỉ đang chạy. */
    fun stop() {
        generation++
        queue.clear()
        setState(State.IDLE)
    }

    private fun setState(s: State) {
        state = s
        onStateChanged?.invoke(s)
    }

    private fun next() {
        if (state != State.RUNNING || inFlight) return
        val step = queue.removeFirstOrNull()
        if (step == null) {
            setState(State.IDLE)
            return
        }
        inFlight = true
        val gen = generation
        when (step) {
            is Step.Wait -> handler.postDelayed({ onStepDone(gen, step, true) }, step.ms)
            is Step.Tap -> {
                val path = Path().apply { moveTo(step.x, step.y) }
                dispatch(step, gen, path, TAP_MS)
            }
            is Step.Stroke -> {
                val pts = step.points
                if (pts.isEmpty()) {
                    handler.post { onStepDone(gen, step, true) }
                } else {
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                    }
                    dispatch(step, gen, path, step.durationMs.coerceAtLeast(1L))
                }
            }
        }
    }

    private fun dispatch(step: Step, gen: Int, path: Path, durationMs: Long) {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                onStepDone(gen, step, true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                onStepDone(gen, step, false)
            }
        }, handler)
        if (!accepted) handler.post { onStepDone(gen, step, false) }
    }

    private fun onStepDone(gen: Int, step: Step, success: Boolean) {
        inFlight = false
        if (gen == generation) {
            if (success) {
                retries = 0
            } else if (retries < MAX_RETRIES) {
                retries++
                queue.addFirst(step)
            } else {
                retries = 0 // bỏ qua bước lỗi, chạy tiếp
            }
        }
        if (state == State.RUNNING) handler.postDelayed({ next() }, GAP_MS)
    }

    private companion object {
        const val TAP_MS = 40L
        const val GAP_MS = 30L
        const val MAX_RETRIES = 2
    }
}
