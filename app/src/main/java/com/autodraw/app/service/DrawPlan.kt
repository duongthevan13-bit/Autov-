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

    /** Cứ bao nhiêu hàng thì tô một nét (1 = tô mọi hàng). Cọ rộng hơn 1 hàng nên tô cách hàng vẫn kín. */
    @Volatile
    var rowStep = 2

    /** Tô thêm lượt dọc (thưa) trước lượt ngang. Mặc định tắt để vẽ nhanh. */
    @Volatile
    var verticalPass = false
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
     * Chọn các ô cho TÂM cọ sao cho nét không lấn ra ngoài vùng màu: chỉ lấy ô cách mép hơn [r] ô.
     * Chỗ hẹp hơn cọ thì lấy đường sống (ô xa mép nhất) để chi tiết nhỏ không bị mất.
     */
    private fun insetSegs(segs: List<ImagePlanner.Seg>, gw: Int, gh: Int, r: Int): List<ImagePlanner.Seg> {
        if (r <= 0 || segs.isEmpty()) return segs
        var x0 = gw
        var x1 = 0
        var y0 = gh
        var y1 = 0
        for (s in segs) {
            x0 = min(x0, s.x0); x1 = max(x1, s.x1); y0 = min(y0, s.row); y1 = max(y1, s.row)
        }
        // Khung bao quanh vùng màu, chừa 1 ô viền (ngoài vùng) mỗi phía.
        val w = x1 - x0 + 3
        val h = y1 - y0 + 3
        val far = w + h
        val dist = IntArray(w * h)
        for (s in segs) for (x in s.x0..s.x1) dist[(s.row - y0 + 1) * w + (x - x0 + 1)] = far
        chamfer(dist, w, h)
        // Khoảng cách tới phần lõi (ô cách mép hơn r).
        val toCore = IntArray(w * h) { if (dist[it] > r) 0 else far }
        chamfer(toCore, w, h)

        fun center(i: Int): Boolean {
            val d = dist[i]
            if (d == 0) return false
            if (d > r) return true
            if (toCore[i] <= r) return false // đã được nét ở phần lõi phủ tới
            return d >= dist[i - 1] && d >= dist[i + 1] && d >= dist[i - w] && d >= dist[i + w] &&
                d >= dist[i - w - 1] && d >= dist[i - w + 1] && d >= dist[i + w - 1] && d >= dist[i + w + 1]
        }

        val out = ArrayList<ImagePlanner.Seg>()
        for (y in 1 until h - 1) {
            var x = 1
            while (x < w - 1) {
                if (!center(y * w + x)) { x++; continue }
                var end = x
                while (end + 1 < w - 1 && center(y * w + end + 1)) end++
                out.add(ImagePlanner.Seg(y + y0 - 1, x + x0 - 1, end + x0 - 1))
                x = end + 1
            }
        }
        return out
    }

    /**
     * Giữ lại mỗi [step] hàng một đoạn. Đoạn ở hàng bị bỏ vẫn được giữ nếu có ô mà các hàng được giữ
     * quanh đó không phủ tới (chi tiết mỏng không bị mất).
     */
    private fun thinRows(segs: List<ImagePlanner.Seg>, gw: Int, gh: Int, step: Int): List<ImagePlanner.Seg> {
        if (step <= 1) return segs
        val kept = BooleanArray(gw * gh)
        for (s in segs) if (s.row % step == 0) for (x in s.x0..s.x1) kept[s.row * gw + x] = true
        return segs.filter { s ->
            s.row % step == 0 || (s.x0..s.x1).any { x ->
                (maxOf(0, s.row - step + 1)..minOf(gh - 1, s.row + step - 1)).none { y -> kept[y * gw + x] }
            }
        }
    }

    /** Đường viền bên trong vùng màu, cách mép [r] ô. */
    private fun contour(segs: List<ImagePlanner.Seg>, gw: Int, gh: Int, r: Int): List<ImagePlanner.Line> {
        if (segs.isEmpty()) return emptyList()
        var x0 = gw
        var x1 = 0
        var y0 = gh
        var y1 = 0
        for (s in segs) {
            x0 = min(x0, s.x0); x1 = max(x1, s.x1); y0 = min(y0, s.row); y1 = max(y1, s.row)
        }
        val w = x1 - x0 + 3
        val h = y1 - y0 + 3
        val dist = IntArray(w * h)
        for (s in segs) for (x in s.x0..s.x1) dist[(s.row - y0 + 1) * w + (x - x0 + 1)] = w + h
        chamfer(dist, w, h)
        val mask = BooleanArray(w * h) { dist[it] == r + 1 }
        return LineTracer.trace(mask, w, h).map { ln ->
            ImagePlanner.Line(FloatArray(ln.xy.size) { i -> ln.xy[i] + if (i % 2 == 0) x0 - 1 else y0 - 1 })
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

    /** Tô các ô của màu [c] bằng nét dọc: lật x/y rồi dùng lại cách nối nét ngang. */
    private fun verticalSteps(
        c: ImagePlanner.PlannedColor, gw: Int, gh: Int, canvas: RectF, cellW: Float, cellH: Float
    ): List<Step> {
        val mask = BooleanArray(gw * gh)
        for (s in c.segs) for (x in s.x0..s.x1) mask[s.row * gw + x] = true
        val columns = ArrayList<ImagePlanner.Seg>() // row = cột, x0..x1 = các hàng
        // Chỉ đi 1 cột trong mỗi 3 cột: cọ đủ rộng để quét phần lớn khe hở.
        for (x in 1 until gw step 3) {
            var y = 0
            while (y < gh) {
                if (!mask[y * gw + x]) { y++; continue }
                var end = y
                while (end + 1 < gh && mask[(end + 1) * gw + x]) end++
                columns.add(ImagePlanner.Seg(x, y, end))
                y = end + 1
            }
        }
        val flipped = RectF(canvas.top, canvas.left, canvas.bottom, canvas.right)
        return buildChains(columns, gw, flipped, cellH, cellW).map { ch ->
            val at = ImagePlanner.Seg(ch.first.x0, ch.first.row, ch.first.row)
            Step.Stroke(ch.pts.map { PointF(it.y, it.x) }, (60 + ch.len * 0.9f).toLong(), at, c.rgb)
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
        verify: Boolean = false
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

        for (c in plan.colors) {
            if (c.isOutline) addVerify()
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
                if (penMode != LINE_PEN) {
                    selectPen(LINE_PEN)
                    penMode = LINE_PEN
                }
                // Viết liền: các đoạn cùng màu nối nhau thành một nét, chỉ nhấc bút khi hết đường nối.
                // Lượt 1 tô dọc, lượt 2 (bên dưới) tô ngang để bớt sót.
                val inner = insetSegs(c.segs, gw, gh, inset)
                if (verticalPass) {
                    val col = ImagePlanner.PlannedColor(c.rgb, c.h, c.s, c.v, inner)
                    steps.addAll(verticalSteps(col, gw, gh, canvas, cellW, cellH))
                }
                for (ch in buildChains(thinRows(inner, gw, gh, rowStep), gh, canvas, cellW, cellH, rowStep)) {
                    steps.add(Step.Stroke(ch.pts, (60 + ch.len * 0.9f).toLong(), ch.first, c.rgb))
                }
                // Một nét liền chạy quanh mép (đã lùi vào) để mép tròn, không còn gai ở đầu nét ngang.
                val edge = ImagePlanner.PlannedColor(c.rgb, c.h, c.s, c.v, c.segs, contour(c.segs, gw, gh, inset))
                steps.addAll(lineSteps(edge, canvas, cellW, cellH))
                steps.addAll(lineSteps(c, canvas, cellW, cellH))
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
        addVerify()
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
