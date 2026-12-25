package com.autodraw.app.service

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.image.LineTracer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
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

    /**
     * Loại bút (thứ tự trong hàng 7 loại bút của HiPaint, đếm từ 0).
     * Bút thứ 1 (số 0) = bút vẽ chính.
     * Khi bắt đầu HiPaint đang chọn bút thứ 1.
     */
    private const val LINE_PEN = 0
    /** Đặt trước mỗi lượt vẽ: thêm một lớp mới trong HiPaint rồi mới vẽ viền. */
    @Volatile
    var lineLayer = false

    /** Số ô mà tâm nét lùi vào trong mép vùng màu (khoảng nửa bề rộng cọ). 0 = không lùi. */
    @Volatile
    var inset = 1

    /** Khoảng cách (ô) giữa hai vòng xoáy. */
    @Volatile
    var rowStep = 2

    /** Kiểu hoạ sĩ: tô nền, tán chỗ chuyển màu bằng bút 2 (cọ mềm), đi viền rồi chấm sáng sau cùng. */
    @Volatile
    var artist = false
    private const val SOFT_PEN = 1 // bút thứ 2 trong HiPaint

    private const val PIXEL_PEN = 2 // bút thứ 3 trong game
    /** Vị trí số 5 trên thanh cỡ cọ, tính theo tỉ lệ từ đầu trái sang đầu phải. */
    private const val PIXEL_SIZE_F = 0.103f

    /** Màu tối (V ≤ ngưỡng này) là nét viền: vẽ bằng bút viền. */
    private const val OUTLINE_V = 0.32f

    /** Độ dài tối đa (px) của một nét liền, để mỗi cử chỉ không quá dài. */
    private const val MAX_CHAIN_PX = 5000f

    private class Chain(val pts: List<PointF>, val len: Float, val first: ImagePlanner.Seg)

    /** Bề dày nét viền theo ô lưới: đủ dày để rõ nét nhưng vẫn mảnh, gọn. */
    private const val LINE_WIDTH_CELLS = 1.5f

    /**
     * Nét viền: mỗi đường cong là MỘT nét liền (không nhấc bút), đi theo điểm đã làm mượt.
     * Nét quá dài được cắt thành các nét nối tiếp đúng tại điểm cắt.
     */
    private fun lineSteps(c: ImagePlanner.PlannedColor, canvas: RectF, cellW: Float, cellH: Float): List<Step> {
        val out = ArrayList<Step>()
        for (ln in c.lines) {
            val n = ln.xy.size / 2
            if (n < 2) continue
            var pts = ArrayList<PointF>()
            var len = 0f
            var first: ImagePlanner.Seg? = null

            for (i in 0 until n) {
                val gx = ln.xy[2 * i]
                val gy = ln.xy[2 * i + 1]
                val x = canvas.left + gx * cellW
                val y = canvas.top + gy * cellH
                if (pts.isEmpty()) {
                    first = ImagePlanner.Seg(gy.toInt().coerceAtLeast(0), gx.toInt().coerceAtLeast(0), gx.toInt().coerceAtLeast(0))
                } else {
                    val last = pts[pts.size - 1]
                    len += hypot(x - last.x, y - last.y)
                }
                pts.add(PointF(x, y))

                if (len >= MAX_CHAIN_PX && i < n - 1) {
                    out.add(Step.Stroke(pts, (60 + len * 0.9f).toLong(), first, c.rgb))
                    pts = ArrayList()
                    pts.add(PointF(x, y))
                    first = ImagePlanner.Seg(gy.toInt().coerceAtLeast(0), gx.toInt().coerceAtLeast(0), gx.toInt().coerceAtLeast(0))
                    len = 0f
                }
            }
            if (pts.size >= 2) out.add(Step.Stroke(pts, (60 + len * 0.9f).toLong(), first, c.rgb))
        }
        return out
    }

    /**
     * Tô mỗi mảng bằng các vòng ôm theo hình dạng của nó, đi từ giữa (vòng nhỏ) ra mép (vòng to).
     * Vòng ngoài cùng cách mép [inset] ô để không lem. Ô nào các vòng không phủ tới thì tô bù ở cuối.
     */
    private fun spiralSteps(
        c: ImagePlanner.PlannedColor, gw: Int, gh: Int, canvas: RectF, cellW: Float, cellH: Float
    ): List<Step> {
        if (c.segs.isEmpty()) return lineSteps(c, canvas, cellW, cellH) // chỉ có đường (vd. lượt tán cọ mềm)
        val mask = BooleanArray(gw * gh)
        for (s in c.segs) for (x in s.x0..s.x1) mask[s.row * gw + x] = true
        val cover = max(1, inset)
        // Khoảng cách giữa hai vòng không được lớn hơn bề rộng cọ.
        val gap = rowStep.coerceIn(1, 2 * cover + 1)
        val seen = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        val out = ArrayList<Step>()
        val rest = ArrayList<ImagePlanner.Seg>()

        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            // Gom một mảng liền nhau (8 hướng).
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            var x0 = gw
            var x1 = 0
            var y0 = gh
            var y1 = 0
            while (head < tail) {
                val i = queue[head++]
                val x = i % gw
                val y = i / gw
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until gw || ny !in 0 until gh) continue
                    val j = ny * gw + nx
                    if (mask[j] && !seen[j]) {
                        seen[j] = true
                        queue[tail++] = j
                    }
                }
            }
            val w = x1 - x0 + 3
            val h = y1 - y0 + 3
            val dist = IntArray(w * h)
            for (k in 0 until tail) {
                val i = queue[k]
                dist[(i / gw - y0 + 1) * w + (i % gw - x0 + 1)] = w + h
            }
            chamfer(dist, w, h)
            var deepest = 0
            for (v in dist) deepest = max(deepest, v)

            val rings = ArrayList<ImagePlanner.Line>()
            var level = inset + 1
            val levels = ArrayList<Int>()
            while (level <= deepest) {
                levels.add(level)
                level += gap
            }
            for (lv in levels.asReversed()) {
                rings.addAll(LineTracer.trace(BooleanArray(w * h) { dist[it] == lv }, w, h))
            }

            // Đánh dấu các ô vòng đã đi qua, rồi tìm ô còn hở.
            val toRing = IntArray(w * h) { w + h }
            for (ln in rings) {
                for (p in 1 until ln.xy.size / 2) {
                    val ax = ln.xy[2 * p - 2]
                    val ay = ln.xy[2 * p - 1]
                    val bx = ln.xy[2 * p] - ax
                    val by = ln.xy[2 * p + 1] - ay
                    val n = hypot(bx, by).toInt() + 1
                    for (s in 0..n) {
                        val px = (ax + bx * s / n).toInt().coerceIn(0, w - 1)
                        val py = (ay + by * s / n).toInt().coerceIn(0, h - 1)
                        toRing[py * w + px] = 0
                    }
                }
            }
            chamfer(toRing, w, h)
            for (y in 1 until h - 1) {
                var x = 1
                while (x < w - 1) {
                    fun open(i: Int) = dist[i] > 0 && toRing[i] > cover
                    if (!open(y * w + x)) { x++; continue }
                    var end = x
                    while (end + 1 < w - 1 && open(y * w + end + 1)) end++
                    rest.add(ImagePlanner.Seg(y + y0 - 1, x + x0 - 1, end + x0 - 1))
                    x = end + 1
                }
            }

            val moved = rings.map { ln ->
                ImagePlanner.Line(FloatArray(ln.xy.size) { i -> ln.xy[i] + if (i % 2 == 0) x0 - 1 else y0 - 1 })
            }
            out.addAll(lineSteps(ImagePlanner.PlannedColor(c.rgb, c.h, c.s, c.v, c.segs, moved), canvas, cellW, cellH))
        }

        for (ch in buildChains(rest, gh, canvas, cellW, cellH)) {
            out.add(Step.Stroke(ch.pts, (60 + ch.len * 0.9f).toLong(), ch.first, c.rgb))
        }
        return out
    }

    private fun lum(rgb: Int): Int =
        (((rgb shr 16) and 255) * 299 + ((rgb shr 8) and 255) * 587 + (rgb and 255) * 114) / 1000

    /**
     * Đường ranh giữa hai màu gần nhau (chuyển bóng), lấy ở phía tối hơn. Đi cọ mềm dọc theo đó
     * cho hai mảng hoà vào nhau. Màu chênh nhiều là mép thật nên giữ sắc.
     */
    private fun blendColors(
        fills: List<ImagePlanner.PlannedColor>, grid: IntArray, gw: Int, gh: Int
    ): List<ImagePlanner.PlannedColor> = fills.indices.mapNotNull { n ->
        val col = fills[n]
        fun soft(j: Int): Boolean {
            val k = grid[j]
            if (k < 0 || k == n) return false
            val o = fills[k].rgb
            val diff = abs(((o shr 16) and 255) - ((col.rgb shr 16) and 255)) +
                abs(((o shr 8) and 255) - ((col.rgb shr 8) and 255)) + abs((o and 255) - (col.rgb and 255))
            return diff in 20..130 && lum(o) > lum(col.rgb)
        }
        var any = false
        val mask = BooleanArray(gw * gh)
        for (s in col.segs) for (x in s.x0..s.x1) {
            val i = s.row * gw + x
            if ((x > 0 && soft(i - 1)) || (x < gw - 1 && soft(i + 1)) ||
                (s.row > 0 && soft(i - gw)) || (s.row < gh - 1 && soft(i + gw))
            ) {
                mask[i] = true
                any = true
            }
        }
        if (!any) return@mapNotNull null
        val lines = LineTracer.trace(mask, gw, gh).filter { it.xy.size >= 6 }
        if (lines.isEmpty()) null
        else ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, emptyList(), lines)
    }

    /** Đốm sáng: mảng nhỏ, rất sáng, xung quanh tối (ánh trong mắt, bóng tóc). */
    private fun highlights(
        fills: List<ImagePlanner.PlannedColor>, grid: IntArray, gw: Int, gh: Int
    ): List<ImagePlanner.PlannedColor> {
        val light = BooleanArray(fills.size) { lum(fills[it].rgb) > 190 }
        val seen = BooleanArray(gw * gh)
        val pick = BooleanArray(gw * gh)
        for (start in grid.indices) {
            if (seen[start] || grid[start] < 0 || !light[grid[start]]) continue
            val cells = ArrayList<Int>()
            var around = 0L
            var edges = 0
            seen[start] = true
            cells.add(start)
            var head = 0
            while (head < cells.size) {
                val i = cells[head++]
                val x = i % gw
                val next = intArrayOf(
                    if (x > 0) i - 1 else -1, if (x < gw - 1) i + 1 else -1,
                    i - gw, if (i + gw < grid.size) i + gw else -1
                )
                for (j in next) {
                    if (j < 0 || grid[j] < 0) continue
                    if (light[grid[j]]) {
                        if (!seen[j]) { seen[j] = true; cells.add(j) }
                    } else {
                        around += lum(fills[grid[j]].rgb)
                        edges++
                    }
                }
            }
            if (cells.size in 3..250 && edges > 0 && around / edges < 140) for (i in cells) pick[i] = true
        }
        return fills.indices.mapNotNull { n ->
            val col = fills[n]
            val segs = ArrayList<ImagePlanner.Seg>()
            for (s in col.segs) {
                var x = s.x0
                while (x <= s.x1) {
                    if (!pick[s.row * gw + x]) { x++; continue }
                    var end = x
                    while (end < s.x1 && pick[s.row * gw + end + 1]) end++
                    segs.add(ImagePlanner.Seg(s.row, x, end))
                    x = end + 1
                }
            }
            if (segs.isEmpty()) null else ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, segs)
        }
    }

    /** Khoảng cách kiểu bàn cờ tới ô gần nhất có giá trị 0 (quét xuôi rồi ngược). */
    private fun chamfer(d: IntArray, w: Int, h: Int) {
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var v = d[i]
            if (x > 0) v = min(v, d[i - 1] + 1)
            if (y > 0) {
                v = min(v, d[i - w] + 1)
                if (x > 0) v = min(v, d[i - w - 1] + 1)
                if (x < w - 1) v = min(v, d[i - w + 1] + 1)
            }
            d[i] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            var v = d[i]
            if (x < w - 1) v = min(v, d[i + 1] + 1)
            if (y < h - 1) {
                v = min(v, d[i + w] + 1)
                if (x > 0) v = min(v, d[i + w - 1] + 1)
                if (x < w - 1) v = min(v, d[i + w + 1] + 1)
            }
            d[i] = v
        }
    }

    /**
     * Nối các đoạn ngang cùng màu nằm ở hàng liền kề (chồng nhau theo x) thành MỘT nét liền: bút không nhấc lên,
     * đi hết đoạn này rồi xuống hàng dưới tại chỗ hai đoạn chồng nhau (nên không tô lấn sang màu khác) và đi tiếp.
     * Bút chỉ "nhảy" (nét mới) khi không còn đoạn cùng màu nối được.
     */
    private fun buildChains(
        segs: List<ImagePlanner.Seg>, gh: Int, canvas: RectF, cellW: Float, cellH: Float, reach: Int = 1
    ): List<Chain> {
        if (segs.isEmpty()) return emptyList()
        val sorted = segs.sortedWith(compareBy({ it.row }, { it.x0 }))
        val n = sorted.size
        val rowStart = IntArray(gh + 2)
        for (sg in sorted) rowStart[sg.row + 1]++
        for (r in 1..gh + 1) rowStart[r] += rowStart[r - 1]
        val used = BooleanArray(n)
        fun xl(sg: ImagePlanner.Seg) = canvas.left + (sg.x0 + 0.25f) * cellW
        fun xr(sg: ImagePlanner.Seg) = canvas.left + (sg.x1 + 0.75f) * cellW
        fun yy(sg: ImagePlanner.Seg) = canvas.top + (sg.row + 0.5f) * cellH
        val chains = ArrayList<Chain>()
        for (i in 0 until n) {
            if (used[i]) continue
            used[i] = true
            var cur = i
            val pts = ArrayList<PointF>()
            var len = 0f
            var curX = xl(sorted[i])
            var curY = yy(sorted[i])
            pts.add(PointF(curX, curY))
            fun go(x: Float, y: Float) {
                len += abs(x - curX) + abs(y - curY)
                pts.add(PointF(x, y))
                curX = x
                curY = y
            }
            go(xr(sorted[i]), curY)
            while (len < MAX_CHAIN_PX) {
                val sg = sorted[cur]
                // Tìm đoạn chưa dùng, chồng lên sg, ở hàng gần nhất bên dưới (cách tối đa [reach] hàng).
                var nxt = -1
                var r2 = sg.row + 1
                while (nxt < 0 && r2 < gh && r2 <= sg.row + reach) {
                    // Tìm (nhị phân) đoạn đầu tiên của hàng có x1 >= sg.x0.
                    var lo = rowStart[r2]
                    var hi = rowStart[r2 + 1]
                    while (lo < hi) {
                        val mid = (lo + hi) ushr 1
                        if (sorted[mid].x1 >= sg.x0) hi = mid else lo = mid + 1
                    }
                    var j = lo
                    while (j < rowStart[r2 + 1]) {
                        if (sorted[j].x0 > sg.x1) break
                        if (!used[j]) { nxt = j; break }
                        j++
                    }
                    r2++
                }
                if (nxt < 0) break
                val t = sorted[nxt]
                used[nxt] = true
                val ovLo = canvas.left + (max(sg.x0, t.x0) + 0.25f) * cellW
                val ovHi = canvas.left + (min(sg.x1, t.x1) + 0.75f) * cellW
                val linkX = curX.coerceIn(ovLo, max(ovLo, ovHi))
                go(linkX, curY)
                                val ny = yy(t)
                go(linkX, ny)
                val a = xl(t)
                val b = xr(t)
                if (abs(linkX - a) <= abs(linkX - b)) { go(a, ny); go(b, ny) } else { go(b, ny); go(a, ny) }
                cur = nxt
            }
            chains.add(Chain(pts, len, sorted[i]))
        }
        return chains
    }
    
    fun toSteps(
        plan: ImagePlanner.Plan,
        cal: Calibration,
        w: Int,
        h: Int,
        canvas: RectF,
        auto: Boolean = false,
        brushMaxPx: Int = 100,
        /** Giá trị H, S, V đang đặt trong HiPaint; được cập nhật khi xong để phần ảnh kế tiếp nối tiếp đúng. */
        state: FloatArray = FloatArray(4),
        /** Thêm bước kiểm tra chỗ chưa tô sau khi tô xong các màu (chỉ nét thủ công). */
        verify: Boolean = false,
        /** Loại bút dùng để tô (0 = bút thứ 1). */
        pen: Int = LINE_PEN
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
        var penMode = if (state.size > 3) state[3].toInt() else 0 // số thứ tự loại bút đang chọn (0 = bút thứ 1)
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

        /** Đổi loại bút: bấm công cụ bút (mở bảng), chọn loại bút thứ [type], rồi đóng bảng. */
        fun selectPen(type: Int) {
            val p = cal.spread(Target.BRUSH_TYPE_FIRST, Target.BRUSH_TYPE_LAST, type, 7)
            steps.add(Step.Tap(penBtn.x, penBtn.y))
            steps.add(Step.Wait(900))
            steps.add(Step.Tap(p.x * w, p.y * h))
            steps.add(Step.Wait(500))
            steps.add(Step.Tap(penBtn.x, penBtn.y))
            steps.add(Step.Wait(900))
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

        var verifyAdded = false
        fun addVerify() {
            if (!verify || verifyAdded || auto || ImagePlanner.pixelGrid > 0) return
            verifyAdded = true
            // Màu phải thấy ở mỗi ô: màu sau đè lên màu trước.
            val expected = IntArray(gw * gh)
            val fills = plan.colors.filter { !it.isOutline }
            for (col in fills) for (s in col.segs) for (x in s.x0..s.x1) expected[s.row * gw + x] = col.rgb
            val snapshot = floatArrayOf(hue.value, sat.value, vl.value, penMode.toFloat())
            steps.add(Step.Verify(expected, gw, gh, canvas, { bad ->
                val missing = fills.mapNotNull { col ->
                    val segs = ArrayList<ImagePlanner.Seg>()
                    for (y in 0 until gh) {
                        var x = 0
                        while (x < gw) {
                            fun need(i: Int) = bad[y * gw + i] && expected[y * gw + i] == col.rgb
                            if (!need(x)) { x++; continue }
                            var end = x
                            while (end + 1 < gw && need(end + 1)) end++
                            segs.add(ImagePlanner.Seg(y, x, end))
                            x = end + 1
                        }
                    }
                    if (segs.isEmpty()) null else ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, segs)
                }
                toSteps(
                    ImagePlanner.Plan(gw, gh, missing, plan.preview),
                    cal, w, h, canvas, false, brushMaxPx, snapshot.copyOf()
                )
            }))
        }

        // Chỉ lượt ngoài cùng (verify = true) mới làm các bước hoạ sĩ.
        val painter = artist && verify && !auto && ImagePlanner.pixelGrid <= 0

        /** Vẽ thêm một nhóm màu bằng bút [type], dùng lại toàn bộ cách đặt màu ở trên. */
        fun extra(colors: List<ImagePlanner.PlannedColor>, type: Int) {
            if (colors.isEmpty()) return
            val st = floatArrayOf(hue.value, sat.value, vl.value, penMode.toFloat())
            steps.addAll(
                toSteps(ImagePlanner.Plan(gw, gh, colors, plan.preview), cal, w, h, canvas, false, brushMaxPx, st, pen = type)
            )
            hue.value = st[0]; sat.value = st[1]; vl.value = st[2]
            penMode = st[3].toInt()
        }

        // Màu (chỉ số trong fills) của từng ô; -1 = không tô.
        val fills = plan.colors.filter { !it.isOutline }
        val grid = IntArray(gw * gh) { -1 }
        if (painter) for ((n, col) in fills.withIndex()) for (s in col.segs) for (x in s.x0..s.x1) grid[s.row * gw + x] = n

        var blended = false
        fun finishFills() {
            addVerify()
            if (painter && !blended) {
                blended = true
                extra(blendColors(fills, grid, gw, gh), SOFT_PEN)
            }
        }

        for (c in plan.colors) {
            if (c.isOutline) finishFills()
            if (c.isOutline && c.lines.isEmpty()) continue
            if (c.isOutline && lineLayer) {
                for (t in listOf(Target.BTN_LAYERS, Target.LAYER_PANEL_ADD, Target.CLOSE_EMPTY)) {
                    val p = pt(t)
                    steps.add(Step.Tap(p.x, p.y))
                    steps.add(Step.Wait(1200))
                }
            }
            steps.add(Step.Tap(colorBtn.x, colorBtn.y))
            steps.add(Step.Wait(900))
            val sliders = arrayOf(hue, sat, vl)
            val targets = floatArrayOf((c.h / 360f).coerceIn(0f, 1f), c.s.coerceIn(0f, 1f), c.v.coerceIn(0f, 1f))
            // Luôn kéo đủ 3 thanh: không đoán màu đang chọn trong HiPaint. H kéo sau cùng,
            // vì khi S hoặc V bằng 0 thì bảng màu có thể không giữ được H.
            for (i in intArrayOf(1, 2, 0)) {
                val s = sliders[i]
                val to = targets[i]
                val from = if (to > 0.5f) to - 0.08f else to + 0.08f
                steps.add(Step.Stroke(listOf(PointF(s.xAt(from), s.y), PointF(s.xAt(to), s.y)), 300))
                steps.add(Step.Wait(150))
                s.value = to
            }
            // Đọc màu thật trong ô xem trước (khi bảng màu còn mở) để biết chỉnh có đúng không.
            steps.add(Step.CheckColor(preview.x, preview.y, c.rgb))
            steps.add(Step.Tap(close.x, close.y))
            steps.add(Step.Wait(900))

            if (c.isOutline) {
                // Viền vẽ cuối cùng, đè lên các mảng màu, bằng các nét cong liền mạch.
                if (!auto) {
                    if (penMode != LINE_PEN) {
                        selectPen(LINE_PEN)
                        penMode = LINE_PEN
                    }
                } else {
                    setSize(fracOf(max(cellW, cellH) * LINE_WIDTH_CELLS))
                }
                steps.addAll(lineSteps(c, canvas, cellW, cellH))
                continue
            }

            if (ImagePlanner.pixelGrid > 0) {
                if (penMode != PIXEL_PEN) {
                    selectPen(PIXEL_PEN)
                    penMode = PIXEL_PEN
                }
                // Đi qua tâm các ô: một ô là một chấm, các ô liền nhau là một đường kéo.
                for (sg in c.segs) {
                    val y = canvas.top + (sg.row + 0.5f) * cellH
                    val a = canvas.left + (sg.x0 + 0.5f) * cellW
                    val len = max((sg.x1 - sg.x0) * cellW, 1f)
                    val n = ceil(len / 30f).toInt().coerceAtLeast(1)
                    val pts = (0..n).map { PointF(a + len * it / n, y) }
                    steps.add(Step.Stroke(pts, (60 + len * 0.9f).toLong(), sg, c.rgb))
                }
                continue
            }

            if (!auto) {
                if (penMode != pen) {
                    selectPen(pen)
                    penMode = pen
                }
                // Tô kiểu xoáy: vòng nhỏ ở giữa lan dần ra mép.
                steps.addAll(spiralSteps(c, gw, gh, canvas, cellW, cellH))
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
        finishFills()
        if (painter) extra(highlights(fills, grid, gw, gh), LINE_PEN) // chấm sáng đè lên trên cùng
        state[0] = hue.value; state[1] = sat.value; state[2] = vl.value
        if (state.size > 3) state[3] = penMode.toFloat()
        return steps
    }

    /** Tốc độ nét đang dùng (chỉ Shizuku mới tăng tốc được). */
    fun speedOf(context: Context): Int = ImageStore.estimateSpeed(context)

    /** Tỉ lệ thời gian thật / tính toán đã đo trên máy này, lưu riêng cho từng mức tốc độ. */
    fun strokeTimeScale(context: Context): Float = context.applicationContext
        .getSharedPreferences("draw_timing", Context.MODE_PRIVATE)
        .getFloat("factor_${speedOf(context)}", 1f)
        .coerceIn(0.3f, 4f)

    fun saveTimeScale(context: Context, speed: Int, factor: Float) {
        context.applicationContext.getSharedPreferences("draw_timing", Context.MODE_PRIVATE)
            .edit().putFloat("factor_$speed", factor.coerceIn(0.3f, 4f)).apply()
    }

    /** Thời gian tính toán của một bước, gồm cả độ trễ giữa hai bước. */
    fun baseCostMs(step: Step, speed: Int): Long = 80L + when (step) {
        // Cùng quy tắc rút ngắn nét như GestureRunner: không dưới 24ms.
        is Step.Stroke -> if (step.seg != null && speed > 1) {
            (step.durationMs / speed).coerceAtLeast(min(step.durationMs, 24L))
        } else step.durationMs
        is Step.Wait -> step.ms
        is Step.Tap -> 40L
        is Step.CheckColor -> 700L
        is Step.Part -> 0L
        is Step.Load -> 0L
        is Step.NextTab -> 1500L
        is Step.Verify -> 2000L
    }

    fun estimateMs(steps: List<Step>, strokeScale: Float = 1f, speed: Int = 1): Long =
        (steps.sumOf { baseCostMs(it, speed) } * strokeScale).toLong()

    /** Số nét vẽ thật (không tính thao tác chỉnh màu / cỡ cọ). */
    fun drawStrokeCount(steps: List<Step>): Int = steps.count { it is Step.Stroke && it.seg != null }
}
