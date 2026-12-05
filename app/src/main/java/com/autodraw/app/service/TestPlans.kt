package com.autodraw.app.service

import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Target

/** Các kịch bản thử để kiểm tra khung vẽ và toạ độ nút đã căn đúng chưa. */
object TestPlans {

    /** Vẽ viền + 2 đường chéo trong khung canvas (toạ độ px). */
    fun drawTest(canvas: RectF): List<Step> {
        val w = canvas.width()
        val h = canvas.height()
        fun p(fx: Float, fy: Float) = PointF(canvas.left + w * fx, canvas.top + h * fy)
        return listOf(
            Step.Stroke(listOf(p(.05f, .05f), p(.95f, .05f), p(.95f, .95f), p(.05f, .95f), p(.05f, .05f)), 2500),
            Step.Wait(300),
            Step.Stroke(listOf(p(.05f, .05f), p(.95f, .95f)), 1200),
            Step.Wait(300),
            Step.Stroke(listOf(p(.95f, .05f), p(.05f, .95f)), 1200)
        )
    }

    private fun tapAt(cal: Calibration, t: Target, w: Int, h: Int): Step {
        val p = cal.point(t)
        return Step.Tap(p.x * w, p.y * h)
    }

    /**
     * Trong HiPaint, bấm một công cụ lần 1 chỉ chọn nó, bấm lần 2 mới mở bảng cỡ cọ/loại cọ.
     * Nên mỗi công cụ bấm 2 lần (cách nhau để không thành chạm đúp), chờ bảng hiện, rồi đóng bằng điểm "Đóng".
     * Bắt đầu khi đang chọn bút: tẩy chọn → mở bảng → đóng; bút chọn → mở bảng → đóng; rồi thử bảng màu.
     */
    fun buttonTest(cal: Calibration, screenW: Int, screenH: Int): List<Step> {
        fun tap(t: Target) = tapAt(cal, t, screenW, screenH)
        val gap = Step.Wait(800)
        val long = Step.Wait(1200)
        return listOf(
            tap(Target.TOOL_ERASER), gap,
            tap(Target.TOOL_ERASER), long,
            tap(Target.CLOSE_EMPTY), gap,
            tap(Target.TOOL_PEN), gap,
            tap(Target.TOOL_PEN), long,
            tap(Target.CLOSE_EMPTY), gap,
            tap(Target.BTN_COLOR), long,
            tap(Target.CLOSE_EMPTY), long
        )
    }

    /** Mở bảng Lớp, chọn hàng lớp 1, mở menu ⚙, đóng menu/bảng bằng "Đóng", rồi chọn chip lớp 1. Không đổi dữ liệu tranh. */
    fun layerTest(cal: Calibration, screenW: Int, screenH: Int): List<Step> {
        fun tap(t: Target) = tapAt(cal, t, screenW, screenH)
        val gap = Step.Wait(800)
        val long = Step.Wait(1200)
        return listOf(
            tap(Target.BTN_LAYERS), long,
            tap(Target.LAYER_ROW_1), gap,
            tap(Target.LAYER_GEAR), long,
            tap(Target.CLOSE_EMPTY), long,
            tap(Target.CLOSE_EMPTY), long,
            tap(Target.LAYER_CHIP_1)
        )
    }
}
