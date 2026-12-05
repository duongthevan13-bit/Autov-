package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.roundToInt

/**
 * Biến ảnh thành kế hoạch vẽ: cắt giữa theo tỉ lệ canvas, thu về lưới thô, gom màu (k-means),
 * làm mịn nhãn, rồi tạo các nét ngang theo từng hàng cho từng màu (sáng → tối).
 */
object ImagePlanner {
    val GRID_W = intArrayOf(40, 64, 96)
    val COLOR_COUNT = intArrayOf(6, 8, 10)
    val DETAIL_NAMES = arrayOf("Thô", "Vừa", "Mịn")

    /** Một nét ngang: hàng [row], từ ô [x0] đến ô [x1] (gồm cả hai). */
    class Seg(val row: Int, val x0: Int, val x1: Int)

    class PlannedColor(val rgb: Int, val h: Float, val s: Float, val v: Float, val segs: List<Seg>)

    class Plan(val gridW: Int, val gridH: Int, val colors: List<PlannedColor>, val preview: Bitmap) {
        val strokeCount: Int get() = colors.sumOf { it.segs.size }
    }

    /** [rows] > 0: lưới có đúng ngần ấy hàng (Progressive); 0: dùng độ rộng lưới theo [detail]. */
    fun plan(src: Bitmap, canvasAspect: Float, detail: Int, rows: Int = 0): Plan {
        val d = detail.coerceIn(0, 2)
        val gw: Int
        val gh: Int
        if (rows > 0) {
            gh = rows.coerceIn(8, MAX_ROWS)
            gw = (gh * canvasAspect).roundToInt().coerceIn(8, 800)
        } else {
            gw = GRID_W[d]
            gh = (gw / canvasAspect).roundToInt().coerceIn(8, 400)
        }
        val k = COLOR_COUNT[d]
        val grid = cropScale(src, gw, gh)
        val n = gw * gh

        val pix = IntArray(n)
        grid.getPixels(pix, 0, gw, 0, 0, gw, gh)
        val r = FloatArray(n)
        val g = FloatArray(n)
        val b = FloatArray(n)
        val lum = FloatArray(n)
        for (i in 0 until n) {
            val a = Color.alpha(pix[i]) / 255f
            r[i] = Color.red(pix[i]) * a + 255f * (1f - a)
            g[i] = Color.green(pix[i]) * a + 255f * (1f - a)
            b[i] = Color.blue(pix[i]) * a + 255f * (1f - a)
            lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
        }

        // k-means, khởi tạo theo phân vị độ sáng để kết quả ổn định.
        val order = (0 until n).sortedBy { lum[it] }
        val cr = FloatArray(k)
        val cg = FloatArray(k)
        val cb = FloatArray(k)
        for (c in 0 until k) {
            val idx = order[(((c + 0.5f) / k) * n).toInt().coerceIn(0, n - 1)]
            cr[c] = r[idx]; cg[c] = g[idx]; cb[c] = b[idx]
        }
        val label = IntArray(n)
        fun assign() {
            for (i in 0 until n) {
                var best = 0
                var bd = Float.MAX_VALUE
                for (c in 0 until k) {
                    val dr = r[i] - cr[c]
                    val dg = g[i] - cg[c]
                    val db = b[i] - cb[c]
                    val dd = dr * dr + dg * dg + db * db
                    if (dd < bd) { bd = dd; best = c }
                }
                label[i] = best
            }
        }
        repeat(10) {
            assign()
            val sr = FloatArray(k)
            val sg = FloatArray(k)
            val sb = FloatArray(k)
            val cnt = IntArray(k)
            for (i in 0 until n) {
                val c = label[i]
                sr[c] += r[i]; sg[c] += g[i]; sb[c] += b[i]; cnt[c]++
            }
            for (c in 0 until k) if (cnt[c] > 0) {
                cr[c] = sr[c] / cnt[c]; cg[c] = sg[c] / cnt[c]; cb[c] = sb[c] / cnt[c]
            }
        }
        assign()

        // Lọc đa số 3x3 để bỏ các điểm lẻ (ít nét hơn, tranh sạch hơn).
        val smooth = IntArray(n)
        val votes = IntArray(k)
        for (y in 0 until gh) for (x in 0 until gw) {
            votes.fill(0)
            for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy
                val xx = x + dx
                if (yy in 0 until gh && xx in 0 until gw) votes[label[yy * gw + xx]]++
            }
            var best = label[y * gw + x]
            for (c in 0 until k) if (votes[c] > votes[best]) best = c
            smooth[y * gw + x] = best
        }

        // Thông tin từng cụm màu.
        val hsv = FloatArray(3)
        val count = IntArray(k)
        for (i in 0 until n) count[smooth[i]]++
        class Cluster(val id: Int, val rgb: Int, val h: Float, val s: Float, val v: Float, val lum: Float, val paper: Boolean)
        val clusters = (0 until k).filter { count[it] > 0 }.map { c ->
            val rgb = Color.rgb(cr[c].roundToInt().coerceIn(0, 255), cg[c].roundToInt().coerceIn(0, 255), cb[c].roundToInt().coerceIn(0, 255))
            Color.colorToHSV(rgb, hsv)
            val l = 0.299f * cr[c] + 0.587f * cg[c] + 0.114f * cb[c]
            Cluster(c, rgb, hsv[0], hsv[1], hsv[2], l, hsv[2] >= 0.93f && hsv[1] <= 0.10f)
        }

        // Cụm gần trắng coi như giấy: không vẽ. Vẽ sáng → tối để nét tối đè lên cuối.
        val planned = clusters.filter { !it.paper }.sortedByDescending { it.lum }.map { cl ->
            val segs = ArrayList<Seg>()
            for (y in 0 until gh) {
                var x = 0
                while (x < gw) {
                    if (smooth[y * gw + x] == cl.id) {
                        val start = x
                        while (x + 1 < gw && smooth[y * gw + x + 1] == cl.id) x++
                        segs.add(Seg(y, start, x))
                    }
                    x++
                }
            }
            PlannedColor(cl.rgb, cl.h, cl.s, cl.v, segs)
        }

        // Ảnh xem trước.
        val paperById = clusters.associate { it.id to it.paper }
        val rgbById = clusters.associate { it.id to it.rgb }
        val small = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        for (i in 0 until n) {
            val id = smooth[i]
            val col = if (paperById[id] == true) 0xFFF2F2F2.toInt() else (rgbById[id] ?: Color.WHITE)
            small.setPixel(i % gw, i / gw, col)
        }
        val scale = (480 / gw).coerceAtLeast(1)
        val preview = Bitmap.createScaledBitmap(small, gw * scale, gh * scale, false)
        return Plan(gw, gh, planned, preview)
    }

    /** Trần tuyệt đối của số hàng; giới hạn thật là chiều cao canvas tính bằng px (mảnh hơn 1 px thì không vẽ được). */
    const val MAX_ROWS = 8640

    /**
     * Đổi giá trị Progressive (0..8640) thành số hàng dùng thật: 0 = tự động (trả 0), còn lại bị chặn
     * bởi [MAX_ROWS] và chiều cao canvas tính bằng px.
     */
    fun effectiveRows(progressive: Int, canvasHeightPx: Float): Int =
        if (progressive <= 0) 0 else minOf(progressive, MAX_ROWS, canvasHeightPx.toInt()).coerceAtLeast(8)

    /** Cắt giữa theo tỉ lệ gw:gh rồi thu nhỏ dần để ít răng cưa. */
    private fun cropScale(src: Bitmap, gw: Int, gh: Int): Bitmap {
        val target = gw.toFloat() / gh
        val srcAspect = src.width.toFloat() / src.height
        var cw = src.width
        var ch = src.height
        if (srcAspect > target) cw = (src.height * target).toInt() else ch = (src.width / target).toInt()
        cw = cw.coerceIn(1, src.width)
        ch = ch.coerceIn(1, src.height)
        val x = (src.width - cw) / 2
        val y = (src.height - ch) / 2
        var bmp = Bitmap.createBitmap(src, x, y, cw, ch)
        while (bmp.width >= gw * 2 && bmp.height >= gh * 2) {
            bmp = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
        }
        return Bitmap.createScaledBitmap(bmp, gw, gh, true)
    }
}
