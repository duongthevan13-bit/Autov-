package com.autodraw.app.service

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Target

/** Các kịch bản thử để kiểm tra khung vẽ và toạ độ nút đã căn đúng chưa. */
object TestPlans {

    /**
     * Vẽ thử: hoa văn tròn NÉT ĐEN (vòng ngoài, vành tam giác, vòng trong, hoa 16 cánh) trong khung canvas,
     * toàn bộ bằng các nét liền nên chạy khoảng 20 giây. Cần: bút đã chọn, màu đen mặc định.
     */
    fun drawTest(canvas: RectF): List<Step> {
        val cx = canvas.centerX()
        val cy = canvas.centerY()
        val r = min(canvas.width(), canvas.height()) / 2f * 0.94f
        val steps = ArrayList<Step>()

        fun stroke(pts: List<PointF>) {
            var len = 0f
            for (i in 1 until pts.size) len += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            steps.add(Step.Stroke(pts, (60 + len * 0.9f).toLong()))
        }

        fun circle(rad: Float, n: Int = 72): List<PointF> =
            (0..n).map {
                val a = (2.0 * PI * it / n).toFloat()
                PointF(cx + rad * cos(a), cy + rad * sin(a))
            }

        // Vòng ngoài.
        stroke(circle(r))
        // Vành tam giác: 24 đỉnh xen kẽ ngoài / trong, đi một nét liền.
        val zig = (0..24).map {
            val a = (2.0 * PI * it / 24 - PI / 2).toFloat()
            val rad = if (it % 2 == 0) r * 0.96f else r * 0.76f
            PointF(cx + rad * cos(a), cy + rad * sin(a))
        }
        stroke(zig)
        // Hai vòng trong.
        stroke(circle(r * 0.76f))
        stroke(circle(r * 0.70f))
        // Hoa 16 cánh: mỗi cánh là một vòng khép kín đi từ tâm ra đầu cánh rồi về tâm.
        fun petal(angle: Float, len: Float, wid: Float) {
            val tipX = cx + len * cos(angle)
            val tipY = cy + len * sin(angle)
            val nx = -sin(angle)
            val ny = cos(angle)
            val pts = ArrayList<PointF>()
            for (side in intArrayOf(1, -1)) {
                for (i in 0..10) {
                    val t = if (side == 1) i / 10f else 1f - i / 10f
                    val bulge = wid * 4f * t * (1f - t) * side
                    pts.add(PointF(cx + (tipX - cx) * t + nx * bulge, cy + (tipY - cy) * t + ny * bulge))
                }
            }
            stroke(pts)
        }
        for (k in 0 until 16) petal((2.0 * PI * k / 16).toFloat(), r * 0.66f, r * 0.12f)
        for (k in 0 until 16) petal((2.0 * PI * (k + 0.5) / 16).toFloat(), r * 0.42f, r * 0.07f)
        // Chấm giữa.
        stroke(circle(r * 0.03f, 12))
        return steps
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

    /**
     * Thử cỡ cọ: với mỗi vị trí thanh trượt trong [fractions] (0..1), mở bảng cỡ cọ, kéo thanh, đóng,
     * rồi vẽ một nét ngang. Đo bề dày nét thật rồi so với cỡ dự kiến để đặt đúng "Cỡ cọ tối đa".
     */
    fun brushTest(cal: Calibration, screenW: Int, screenH: Int, canvas: RectF, fractions: FloatArray): List<Step> {
        val a = cal.point(Target.BRUSH_SIZE_MIN)
        val b = cal.point(Target.BRUSH_SIZE_MAX)
        val y = (a.y + b.y) / 2f * screenH
        val x0 = a.x * screenW
        val x1 = b.x * screenW
        val pen = tapAt(cal, Target.TOOL_PEN, screenW, screenH)
        val close = tapAt(cal, Target.CLOSE_EMPTY, screenW, screenH)
        val steps = ArrayList<Step>()
        for ((i, f) in fractions.withIndex()) {
            steps.add(pen); steps.add(Step.Wait(900))
            steps.add(Step.Stroke(listOf(PointF(x0, y), PointF(x0 + (x1 - x0) * f, y)), 300))
            steps.add(Step.Wait(150))
            steps.add(close); steps.add(Step.Wait(900))
            val yy = canvas.top + canvas.height() * (i + 1) / (fractions.size + 1)
            steps.add(Step.Stroke(listOf(PointF(canvas.left + canvas.width() * 0.1f, yy), PointF(canvas.left + canvas.width() * 0.9f, yy)), 900))
            steps.add(Step.Wait(300))
        }
        return steps
    }
}
