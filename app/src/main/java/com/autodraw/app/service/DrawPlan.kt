package com.autodraw.app.service

import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Đổi [ImagePlanner.Plan] thành danh sách [Step]: với mỗi màu, mở bảng màu → kéo thanh H/S/V →
 * đóng bảng → vẽ các nét của màu đó.
 *
 * Hai kiểu nét:
 *  - Thủ công ([auto] = false): nét ngang mảnh, người dùng tự chỉnh cỡ cọ bằng chiều cao một hàng.
 *  - Tự động ([auto] = true): app tự chỉnh cỡ cọ theo lưới của ảnh. Vùng màu phẳng rộng được tô bằng
 *    cọ to (phủ nhiều hàng một nét), phần còn lại (viền, chi tiết, đầu mút) tô bằng cọ nhỏ vừa một hàng.
 *    Đầu nét được thu vào nửa cỡ cọ để đầu tròn của cọ không tràn sang ô màu khác.
 *
 * Giả định lúc bắt đầu: HiPaint đang ở màu mặc định (H=0, S=0, V=0) và đã chọn bút.
 */
object DrawPlan {

    private class Slider(val min: PointF, val max: PointF, var value: Float) {
        val y: Float get() = (min.y + max.y) / 2f
        fun xAt(f: Float) = min.x + (max.x - min.x) * f
    }

    /** Cỡ cọ tối thiểu giả định (px) của app vẽ; cỡ ở đầu phải thanh do người dùng đặt (brushMaxPx). */
    private const val BRUSH_MIN_PX = 1f

    fun toSteps(
        plan: ImagePlanner.Plan,
        cal: Calibration,
        w: Int,
        h: Int,
        canvas: RectF,
        auto: Boolean = false,
        brushMaxPx: Int = 100,
        /** Giá trị H, S, V đang đặt trong HiPaint; được cập nhật khi xong để phần ảnh kế tiếp nối tiếp đúng. */
        state: FloatArray = FloatArray(3)
    ): List<Step> {
        fun pt(t: Target): PointF {
            val p = cal.point(t)
            return PointF(p.x * w, p.y * h)
        }
        val hue = Slider(pt(Target.HUE_MIN), pt(Target.HUE_MAX), 0f)
        val sat = Slider(pt(Target.SAT_MIN), pt(Target.SAT_MAX), 0f)
        val vl = Slider(pt(Target.VAL_MIN), pt(Target.VAL_MAX), 0f)
        val size = Slider(pt(Target.BRUSH_SIZE_MIN), pt(Target.BRUSH_SIZE_MAX), -1f) // -1 = chưa biết
        hue.value = state[0]; sat.value = state[1]; vl.value = state[2]
        val colorBtn = pt(Target.BTN_COLOR)
        val penBtn = pt(Target.TOOL_PEN)
        val close = pt(Target.CLOSE_EMPTY)
        val preview = pt(Target.COLOR_PREVIEW)
        val gw = plan.gridW
        val gh = plan.gridH
        val cellW = canvas.width() / gw
        val cellH = canvas.height() / gh

        val maxPx = max(brushMaxPx.toFloat(), 4f)
        fun fracOf(d: Float) = ((d - BRUSH_MIN_PX) / (maxPx - BRUSH_MIN_PX)).coerceIn(0f, 1f)
        fun diaOf(f: Float) = BRUSH_MIN_PX + f * (maxPx - BRUSH_MIN_PX)

        // Cỡ cọ nhỏ: vừa một hàng, dư 10% để các hàng liền kề không hở. Cỡ cọ to: phủ k hàng một nét.
        val fineF = fracOf(cellH * 1.1f)
        val fineD = diaOf(fineF)
        val k = min(((gh / 32).coerceIn(2, 5)), floor(maxPx / cellH).toInt())
        val thickF = fracOf(k * cellH)
        val thickD = diaOf(thickF)
        val thickOk = auto && k >= 2 && thickD >= fineD * 1.5f

        val steps = ArrayList<Step>()

        fun setSize(f: Float) {
            if (size.value >= 0f && abs(f - size.value) <= 0.004f) return
            steps.add(Step.Tap(penBtn.x, penBtn.y)) // bút đang chọn: bấm một lần mở bảng cỡ cọ
            steps.add(Step.Wait(900))
            val fromX = if (size.value < 0f) size.min.x else size.xAt(size.value)
            steps.add(Step.Stroke(listOf(PointF(fromX, size.y), PointF(size.xAt(f), size.y)), 300))
            steps.add(Step.Wait(150))
            steps.add(Step.Tap(close.x, close.y))
            steps.add(Step.Wait(900))
            size.value = f
        }

        /** Nét ngang từ mép trái xa tới mép phải xb, cỡ cọ d; thu đầu mút vào d/2 (đầu cọ tròn). */
        fun hStroke(xa: Float, xb: Float, y: Float, d: Float, seg: ImagePlanner.Seg, rows: Int, rgb: Int): Step {
            var a = xa + d / 2f
            var b = xb - d / 2f
            if (b < a) {
                val m = (xa + xb) / 2f
                a = m - 0.5f
                b = m + 0.5f
            }
            val len = b - a
            val parts = ceil(len / 30f).toInt().coerceAtLeast(1)
            val pts = (0..parts).map { PointF(a + len * it / parts, y) }
            return Step.Stroke(pts, (60 + len * 0.9f).toLong(), seg, rgb, rows)
        }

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
            // Đọc màu thật trong ô xem trước (khi bảng màu còn mở) để biết chỉnh có đúng không.
            steps.add(Step.CheckColor(preview.x, preview.y, c.rgb))
            steps.add(Step.Tap(close.x, close.y))
            steps.add(Step.Wait(900))

            if (!auto) {
                // Kiểu thủ công (như cũ).
                for (seg in c.segs) {
                    val x0 = canvas.left + (seg.x0 + 0.25f) * cellW
                    val x1 = canvas.left + (seg.x1 + 0.75f) * cellW
                    val y = canvas.top + (seg.row + 0.5f) * cellH
                    val len = x1 - x0
                    val parts = ceil(len / 30f).toInt().coerceAtLeast(1)
                    val pts = (0..parts).map { PointF(x0 + len * it / parts, y) }
                    steps.add(Step.Stroke(pts, (60 + len * 0.9f).toLong(), seg, c.rgb))
                }
                continue
            }

            // Kiểu tự động: dựng mặt nạ ô của màu này.
            val mask = BooleanArray(gw * gh)
            for (seg in c.segs) for (x in seg.x0..seg.x1) mask[seg.row * gw + x] = true
            val covered = BooleanArray(gw * gh)

            val thick = ArrayList<Step>()
            if (thickOk) {
                fun fullCol(x: Int, y0: Int): Boolean {
                    for (i in 0 until k) if (!mask[(y0 + i) * gw + x]) return false
                    return true
                }
                var y0 = 0
                while (y0 + k <= gh) {
                    var x = 0
                    while (x < gw) {
                        if (fullCol(x, y0)) {
                            val start = x
                            while (x + 1 < gw && fullCol(x + 1, y0)) x++
                            // Chỉ dùng cọ to cho vùng đủ rộng; k ô ở hai đầu để cọ nhỏ tô (đầu cọ to là hình tròn).
                            if (x - start + 1 >= 2 * k + 2) {
                                val yc = canvas.top + (y0 + k / 2f) * cellH
                                thick.add(
                                    hStroke(
                                        canvas.left + start * cellW, canvas.left + (x + 1) * cellW, yc,
                                        thickD, ImagePlanner.Seg(y0, start, x), k, c.rgb
                                    )
                                )
                                for (yy in y0 until y0 + k) for (xx in (start + k)..(x - k)) covered[yy * gw + xx] = true
                            }
                        }
                        x++
                    }
                    y0 += k
                }
            }

            val fine = ArrayList<Step>()
            for (y in 0 until gh) {
                var x = 0
                while (x < gw) {
                    if (mask[y * gw + x] && !covered[y * gw + x]) {
                        val start = x
                        while (x + 1 < gw && mask[y * gw + x + 1] && !covered[y * gw + x + 1]) x++
                        fine.add(
                            hStroke(
                                canvas.left + start * cellW, canvas.left + (x + 1) * cellW,
                                canvas.top + (y + 0.5f) * cellH, fineD, ImagePlanner.Seg(y, start, x), 1, c.rgb
                            )
                        )
                    }
                    x++
                }
            }

            // Bắt đầu bằng loại cọ gần với cỡ đang dùng để bớt số lần đổi cỡ.
            val thickFirst = size.value >= 0f && abs(size.value - thickF) < abs(size.value - fineF)
            if (thickFirst) {
                if (thick.isNotEmpty()) { setSize(thickF); steps.addAll(thick) }
                if (fine.isNotEmpty()) { setSize(fineF); steps.addAll(fine) }
            } else {
                if (fine.isNotEmpty()) { setSize(fineF); steps.addAll(fine) }
                if (thick.isNotEmpty()) { setSize(thickF); steps.addAll(thick) }
            }
        }
        state[0] = hue.value; state[1] = sat.value; state[2] = vl.value
        return steps
    }

    /** Ước lượng thô thời gian chạy (ms): thời lượng từng bước + ~80ms trễ mỗi bước. */
    fun estimateMs(steps: List<Step>): Long = steps.sumOf {
        when (it) {
            is Step.Stroke -> it.durationMs
            is Step.Wait -> it.ms
            is Step.Tap -> 40L
            is Step.CheckColor -> 700L
            is Step.Part -> 0L
            is Step.Load -> 0L
        } + 80L
    }

    /** Số nét vẽ thật (không tính thao tác chỉnh màu / cỡ cọ). */
    fun drawStrokeCount(steps: List<Step>): Int = steps.count { it is Step.Stroke && it.seg != null }
}
