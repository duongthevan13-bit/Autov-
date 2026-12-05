package com.autodraw.app.service

import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Đổi [ImagePlanner.Plan] thành danh sách [Step]: với mỗi màu, mở bảng màu → kéo thanh H/S/V →
 * đóng bảng → vẽ các nét ngang của màu đó.
 *
 * Giả định lúc bắt đầu: HiPaint đang ở màu mặc định (H=0, S=0, V=0) và đã chọn bút.
 */
object DrawPlan {

    private class Slider(val min: PointF, val max: PointF, var value: Float) {
        val y: Float get() = (min.y + max.y) / 2f
        fun xAt(f: Float) = min.x + (max.x - min.x) * f
    }

    fun toSteps(plan: ImagePlanner.Plan, cal: Calibration, w: Int, h: Int, canvas: RectF): List<Step> {
        fun pt(t: Target): PointF {
            val p = cal.point(t)
            return PointF(p.x * w, p.y * h)
        }
        val hue = Slider(pt(Target.HUE_MIN), pt(Target.HUE_MAX), 0f)
        val sat = Slider(pt(Target.SAT_MIN), pt(Target.SAT_MAX), 0f)
        val vl = Slider(pt(Target.VAL_MIN), pt(Target.VAL_MAX), 0f)
        val colorBtn = pt(Target.BTN_COLOR)
        val close = pt(Target.CLOSE_EMPTY)
        val cellW = canvas.width() / plan.gridW
        val cellH = canvas.height() / plan.gridH

        val steps = ArrayList<Step>()
        for (c in plan.colors) {
            steps.add(Step.Tap(colorBtn.x, colorBtn.y))
            steps.add(Step.Wait(900))
            val sliders = arrayOf(hue, sat, vl)
            val targets = floatArrayOf((c.h / 360f).coerceIn(0f, 1f), c.s.coerceIn(0f, 1f), c.v.coerceIn(0f, 1f))
            for (i in sliders.indices) {
                val s = sliders[i]
                val to = targets[i]
                if (abs(to - s.value) > 0.004f) {
                    steps.add(Step.Stroke(listOf(PointF(s.xAt(s.value), s.y), PointF(s.xAt(to), s.y)), 300))
                    steps.add(Step.Wait(150))
                    s.value = to
                }
            }
            steps.add(Step.Tap(close.x, close.y))
            steps.add(Step.Wait(900))

            for (seg in c.segs) {
                val x0 = canvas.left + (seg.x0 + 0.25f) * cellW
                val x1 = canvas.left + (seg.x1 + 0.75f) * cellW
                val y = canvas.top + (seg.row + 0.5f) * cellH
                val len = x1 - x0
                val parts = ceil(len / 30f).toInt().coerceAtLeast(1)
                val pts = (0..parts).map { PointF(x0 + len * it / parts, y) }
                steps.add(Step.Stroke(pts, (60 + len * 0.9f).toLong()))
            }
        }
        return steps
    }

    /** Ước lượng thô thời gian chạy (ms): thời lượng từng bước + ~80ms trễ mỗi bước. */
    fun estimateMs(steps: List<Step>): Long = steps.sumOf {
        when (it) {
            is Step.Stroke -> it.durationMs
            is Step.Wait -> it.ms
            is Step.Tap -> 40L
        } + 80L
    }
}
