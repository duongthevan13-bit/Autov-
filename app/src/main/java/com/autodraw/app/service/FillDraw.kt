package com.autodraw.app.service

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.REF_W
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore

/** Mảng lớn: vẽ khung kín cùng màu rồi đổ. Chi tiết nhỏ: tô nét sau cùng. */
object FillDraw {
    private const val PEN = 1 // bút thứ 2
    private const val ROWS = 240
    private const val MIN_CELLS = 60

    private class Region(
        val rgb: Int,
        val path: List<Int>,
        val inside: Int,
        val box: Int,
        /** Các ô của mảng (không nới). */
        val cells: Set<Int>,
        /** Các ô của mảng đã nới 1 ô: vùng khung vẽ phủ tới. */
        val wide: Set<Int>
    )

    /** Số điểm canh ngoài mảng dùng để phát hiện sơn tràn. */
    private const val WATCH_POINTS = 10

    // Thuận kim đồng hồ: Đ, ĐN, N, TN, T, TB, B, ĐB
    private val DX = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
    private val DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)

    fun steps(ctx: Context, cal: Calibration, w: Int, h: Int): List<Step> {
        val c = cal.canvas()
        val canvas = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val src = ImageStore.load(ctx) ?: error("Chưa chọn ảnh")
        val plan = ImagePlanner.plan(
            src, canvas.width() / canvas.height(), ImageStore.detail(ctx), ROWS, ImagePlanner.FIT_WHOLE,
            ImagePlanner.isDarkBackground(src), false, ImageStore.maxRamMb(ctx), smart = 1
        )
        val gw = plan.gridW
        val gh = plan.gridH
        val grid = IntArray(gw * gh)
        for (col in plan.colors) for (s in col.segs) for (x in s.x0..s.x1) grid[s.row * gw + x] = col.rgb

        val seen = BooleanArray(gw * gh)
        val filled = BooleanArray(gw * gh)
        val regions = ArrayList<Region>()
        for (start in grid.indices) {
            val rgb = grid[start]
            if (rgb == 0 || seen[start]) continue
            val cells = hashSetOf(start)
            val todo = arrayListOf(start)
            seen[start] = true
            while (todo.isNotEmpty()) {
                val i = todo.removeAt(todo.lastIndex)
                for (d in 0 until 8 step 2) {
                    val x = i % gw + DX[d]
                    val y = i / gw + DY[d]
                    if (x !in 0 until gw || y !in 0 until gh) continue
                    val j = y * gw + x
                    if (!seen[j] && grid[j] == rgb) { seen[j] = true; cells.add(j); todo.add(j) }
                }
            }
            if (cells.size < MIN_CELLS) continue
            // Điểm đổ phải cách mép ít nhất 2 ô.
            val inside = cells.firstOrNull { i ->
                (-2..2).all { dy -> (-2..2).all { dx -> i % gw + dx in 0 until gw && (i + dy * gw + dx) in cells } }
            } ?: continue
            // Kết hợp hai cách: chỉ coi phần ruột là do đổ màu; dải mép 2 ô vẫn tô từng hàng cho sắc nét.
            for (i in cells) {
                filled[i] = (-2..2).all { dy ->
                    (-2..2).all { dx -> i % gw + dx in 0 until gw && (i + dy * gw + dx) in cells }
                }
            }
            val bw = cells.maxOf { it % gw } - cells.minOf { it % gw } + 1
            val bh = cells.maxOf { it / gw } - cells.minOf { it / gw } + 1
            // Nới khung ra 1 ô để hai mảng kề nhau chồng mép, không còn khe trắng.
            val wide = HashSet(cells)
            for (i in cells) for (d in 0 until 8 step 2) {
                val x = i % gw + DX[d]
                val y = i / gw + DY[d]
                if (x in 0 until gw && y in 0 until gh) wide.add(y * gw + x)
            }
            regions.add(Region(rgb, outline(wide, wide.minOf { it }, gw), inside, bw * bh, cells, wide))
        }
        // Mảng bao ngoài đổ trước, mảng nằm trong đổ sau.
        regions.sortByDescending { it.box }

        fun point(i: Int) = PointF(
            canvas.left + (i % gw + 0.5f) * canvas.width() / gw,
            canvas.top + (i / gw + 0.5f) * canvas.height() / gh
        )

        val state = FloatArray(4)
        val out = ArrayList<Step>()
        val pen = cal.point(Target.TOOL_PEN)
        fun tap(x: Float, y: Float) {
            out.add(Step.Tap(x, y))
            out.add(Step.Wait(600))
        }
        fun paint(colors: List<ImagePlanner.PlannedColor>, st: FloatArray = state) = DrawPlan.toSteps(
            ImagePlanner.Plan(gw, gh, colors, plan.preview), cal, w, h, canvas, false, ImageStore.brushMaxPx(ctx), st
        )
        val undo = cal.point(Target.UNDO)
        val undoPt = PointF(undo.x * w, undo.y * h)
        // Các ô đã được tô xong (khung đã đổ); điểm canh chỉ lấy ở ô còn trống để thấy được sơn tràn.
        val done = BooleanArray(gw * gh)

        /** Chọn vài điểm trải đều ở chỗ còn trống và nằm ngoài mảng [r]. */
        fun watchPoints(r: Region): List<PointF> {
            val total = gw * gh
            val stride = maxOf(1, total / (WATCH_POINTS * 6))
            val list = ArrayList<PointF>()
            var i = stride / 2
            while (i < total && list.size < WATCH_POINTS) {
                if (!done[i] && i !in r.wide) list.add(point(i))
                i += stride
            }
            return list
        }

        /** Tô thay thế phần ruột của mảng [r] bằng từng nét (dùng khi sơn tràn và đã hoàn tác). */
        fun fallbackFor(r: Region, col: ImagePlanner.PlannedColor, st0: FloatArray): List<Step> {
            val segs = ArrayList<ImagePlanner.Seg>()
            for (row in 0 until gh) {
                var x = 0
                while (x < gw) {
                    if (!(filled[row * gw + x] && (row * gw + x) in r.cells)) { x++; continue }
                    var e = x
                    while (e + 1 < gw && filled[row * gw + e + 1] && (row * gw + e + 1) in r.cells) e++
                    segs.add(ImagePlanner.Seg(row, x, e))
                    x = e + 1
                }
            }
            if (segs.isEmpty()) return emptyList()
            val out2 = ArrayList<Step>()
            out2.add(Step.Tap(pen.x * w, pen.y * h))
            out2.add(Step.Wait(600))
            val half2 = canvas.height() / gh / 2f
            for (st in paint(listOf(ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, segs)), st0)) {
                out2.add(st)
                if (st is Step.Stroke && st.seg != null) {
                    out2.add(st.copy(points = st.points.map { PointF(it.x, it.y + half2) }))
                }
            }
            return out2
        }

        DrawPlan.forcePen = PEN
        try {
            for ((n, r) in regions.withIndex()) {
                val col = plan.colors.first { it.rgb == r.rgb }
                val dummy = listOf(ImagePlanner.Seg(0, 0, 0))
                if (n > 0) tap(pen.x * w, pen.y * h)
                // Chỉ lấy phần chọn bút và chỉnh màu, bỏ nét mẫu.
                out.addAll(paint(listOf(ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, dummy)))
                    .filterNot { it is Step.Stroke && it.seg != null })
                // Đi hết khung rồi đi lố thêm vài ô để chắc chắn khép kín.
                val pts = (r.path + r.path.take(4)).map { point(it) }
                var len = 0f
                for (k in 1 until pts.size) len += PointF.length(pts[k].x - pts[k - 1].x, pts[k].y - pts[k - 1].y)
                val frame = Step.Stroke(pts, (200 + len * 2f).toLong(), dummy[0], r.rgb)
                // Vẽ khung hai lượt cho chắc khép kín: chỉ cần hở một khe là sơn tràn cả tranh.
                out.add(frame)
                out.add(frame)
                tap(447f / REF_W * w, pen.y * h) // thùng sơn
                val p = point(r.inside)
                // Đổ có kiểm tra: tràn thì tự hoàn tác và tô mảng này bằng nét.
                val snap = state.copyOf() // trạng thái màu/bút tại thời điểm này, dùng khi phải tô thay thế
                out.add(
                    Step.GuardedFill(PointF(p.x, p.y), watchPoints(r), undoPt) {
                        val prev = DrawPlan.forcePen
                        DrawPlan.forcePen = PEN
                        try { fallbackFor(r, col, snap) } finally { DrawPlan.forcePen = prev }
                    }
                )
                for (i in r.wide) done[i] = true
            }
            val rest = plan.colors.mapNotNull { col ->
                val segs = ArrayList<ImagePlanner.Seg>()
                for (row in 0 until gh) {
                    var x = 0
                    while (x < gw) {
                        fun need(e: Int) = grid[row * gw + e] == col.rgb && !filled[row * gw + e]
                        if (!need(x)) { x++; continue }
                        var e = x
                        while (e + 1 < gw && need(e + 1)) e++
                        segs.add(ImagePlanner.Seg(row, x, e))
                        x = e + 1
                    }
                }
                if (segs.isEmpty()) null else ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, segs)
            }
            if (regions.isNotEmpty()) tap(pen.x * w, pen.y * h)
            // Chi tiết nhỏ tô hai lượt, lệch nửa hàng, để nét không bị đứt sọc.
            val half = canvas.height() / gh / 2f
            for (step in paint(rest)) {
                out.add(step)
                if (step is Step.Stroke && step.seg != null) {
                    out.add(step.copy(points = step.points.map { PointF(it.x, it.y + half) }))
                }
            }
            // Đang bật "viền nét": vẽ viền cong liền mạch sau cùng.
            if (ImageStore.smart(ctx) >= 2) {
                val lines = ImagePlanner.plan(
                    src, canvas.width() / canvas.height(), ImageStore.detail(ctx), ROWS, ImagePlanner.FIT_WHOLE,
                    ImagePlanner.isDarkBackground(src), false, ImageStore.maxRamMb(ctx), smart = 2
                )
                out.addAll(DrawPlan.toSteps(
                    ImagePlanner.Plan(lines.gridW, lines.gridH, lines.colors.filter { it.isOutline }, lines.preview),
                    cal, w, h, canvas, false, ImageStore.brushMaxPx(ctx), state
                ))
            }
        } finally {
            DrawPlan.forcePen = -1
        }
        return out
    }

    /** Dò đường bao ngoài (Moore); [start] là ô trên cùng bên trái của mảng. */
    private fun outline(cells: Set<Int>, start: Int, gw: Int): List<Int> {
        val path = arrayListOf(start)
        var p = start
        var dir = 0
        var first = -1
        repeat(cells.size * 4 + 8) {
            var moved = false
            for (k in 0 until 8) {
                val d = (dir + 6 + k) % 8
                val x = p % gw + DX[d]
                val j = p + DY[d] * gw + DX[d]
                if (x !in 0 until gw || j !in cells) continue
                if (p == start && d == first) return path
                if (first < 0) first = d
                p = j
                dir = d
                path.add(j)
                moved = true
                break
            }
            if (!moved) return path
        }
        return path
    }
}
