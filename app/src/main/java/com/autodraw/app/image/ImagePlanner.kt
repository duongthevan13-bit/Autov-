package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlin.math.roundToInt

/**
 * Biến ảnh thành kế hoạch vẽ: cắt giữa theo tỉ lệ canvas, thu về lưới thô, gom màu (k-means),
 * làm mịn nhãn, rồi tạo các nét ngang theo từng hàng cho từng màu (sáng → tối).
 */
object ImagePlanner {
    val GRID_W = intArrayOf(96, 160, 256)
    val COLOR_COUNT = intArrayOf(12, 20, 32)
    val DETAIL_NAMES = arrayOf("Thô", "Vừa", "Mịn")

    /** Cách đặt ảnh vào khung canvas. */
    const val FIT_FILL = 0     // lấp đầy khung, cắt phần thừa ở giữa (mất rìa ảnh)
    const val FIT_WHOLE = 1    // vẽ TOÀN BỘ ảnh, giữ tỉ lệ, phần dư để trống (giấy trắng)
    const val FIT_STRETCH = 2  // vẽ TOÀN BỘ ảnh, kéo giãn kín khung (có thể méo)
    val FIT_NAMES = arrayOf("Lấp đầy (cắt rìa)", "Toàn bộ ảnh (giữ tỉ lệ)", "Kéo giãn kín khung")
    val FIT_SHORT = arrayOf("Cắt", "Toàn bộ", "Giãn")

    /** Một nét ngang: hàng [row], từ ô [x0] đến ô [x1] (gồm cả hai). */
    class Seg(val row: Int, val x0: Int, val x1: Int)

    class PlannedColor(val rgb: Int, val h: Float, val s: Float, val v: Float, val segs: List<Seg>)

    class Plan(val gridW: Int, val gridH: Int, val colors: List<PlannedColor>, val preview: Bitmap) {
        val strokeCount: Int get() = colors.sumOf { it.segs.size }
    }

    /** [rows] > 0: lưới có đúng ngần ấy hàng (Progressive); 0: dùng độ rộng lưới theo [detail]. [fit]: xem FIT_*. */
    fun plan(src: Bitmap, canvasAspect: Float, detail: Int, rows: Int = 0, fit: Int = FIT_WHOLE): Plan {
        val d = detail.coerceIn(0, 2)
        val gw: Int
        val gh: Int
        if (rows > 0) {
            gh = rows.coerceIn(8, MAX_ROWS)
            gw = (gh * canvasAspect).roundToInt().coerceIn(8, 50000)
        } else {
            gw = GRID_W[d]
            gh = (gw / canvasAspect).roundToInt().coerceIn(8, 50000)
        }
        val k = COLOR_COUNT[d]
        val darkPaper = hasDarkBorder(src)
        val grid = fitScale(src, gw, gh, fit, darkPaper)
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

        // k-means chạy trên mẫu con (tối đa ~40000 điểm) cho nhanh; khởi tạo theo phân vị độ sáng.
        val stepS = maxOf(1, n / 40000)
        val sample = (0 until n step stepS).sortedBy { lum[it] }
        val sn = sample.size
        val cr = FloatArray(k)
        val cg = FloatArray(k)
        val cb = FloatArray(k)
        for (c in 0 until k) {
            val idx = sample[(((c + 0.5f) / k) * sn).toInt().coerceIn(0, sn - 1)]
            cr[c] = r[idx]; cg[c] = g[idx]; cb[c] = b[idx]
        }
        val label = IntArray(n)
        fun assignOne(i: Int) {
            run {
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
        fun assign() { for (i in 0 until n) assignOne(i) }
        repeat(25) {
            for (i in sample) assignOne(i)
            val sr = FloatArray(k)
            val sg = FloatArray(k)
            val sb = FloatArray(k)
            val cnt = IntArray(k)
            for (i in sample) {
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
        if (d > 0) System.arraycopy(label, 0, smooth, 0, n)
        else for (y in 0 until gh) for (x in 0 until gw) {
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
            Cluster(c, rgb, hsv[0], hsv[1], hsv[2], l, if (darkPaper) hsv[2] <= 0.12f else (hsv[2] >= 0.93f && hsv[1] <= 0.10f))
        }

        // Cụm gần trắng coi như giấy: không vẽ. Vẽ sáng → tối để nét tối đè lên cuối.
        // Một lượt quét duy nhất cho mọi màu (thay vì quét cả lưới cho từng màu).
        val segsById = HashMap<Int, ArrayList<Seg>>()
        for (cl in clusters) if (!cl.paper) segsById[cl.id] = ArrayList()
        for (y in 0 until gh) {
            val base = y * gw
            var x = 0
            while (x < gw) {
                val id = smooth[base + x]
                var e = x
                while (e + 1 < gw && smooth[base + e + 1] == id) e++
                segsById[id]?.add(Seg(y, x, e))
                x = e + 1
            }
        }
        val planned = clusters.filter { !it.paper }.sortedByDescending { it.lum }.map { cl ->
            PlannedColor(cl.rgb, cl.h, cl.s, cl.v, segsById[cl.id] ?: ArrayList())
        }

        // Ảnh xem trước.
        val paperById = clusters.associate { it.id to it.paper }
        val rgbById = clusters.associate { it.id to it.rgb }
        val small = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        val paperCol = if (darkPaper) 0xFF010101.toInt() else 0xFFF2F2F2.toInt()
        val outPx = IntArray(n)
        for (i in 0 until n) {
            val id = smooth[i]
            outPx[i] = if (paperById[id] == true) paperCol else (rgbById[id] ?: Color.WHITE)
        }
        small.setPixels(outPx, 0, gw, 0, 0, gw, gh)
        val scale = (480 / gw).coerceAtLeast(1)
        val preview = Bitmap.createScaledBitmap(small, gw * scale, gh * scale, false)
        return Plan(gw, gh, planned, preview)
    }

    /** Trần tuyệt đối của số hàng; giới hạn thật là chiều cao canvas tính bằng px (mảnh hơn 1 px thì không vẽ được). */
    const val MAX_ROWS = 50000

    /**
     * Đổi giá trị Progressive (0..8640) thành số hàng dùng thật: 0 = tự động (trả 0), còn lại bị chặn
     * bởi [MAX_ROWS] và chiều cao canvas tính bằng px.
     */
    fun effectiveRows(progressive: Int, canvasHeightPx: Float): Int =
        if (progressive <= 0) 0 else minOf(progressive, MAX_ROWS, canvasHeightPx.toInt()).coerceAtLeast(8)

    /** Viền ảnh gần như đen (logo trắng trên nền đen): coi nền đen là giấy (không vẽ), còn màu sáng thì vẽ. */
    private fun hasDarkBorder(src: Bitmap): Boolean {
        var sum = 0f
        var cnt = 0
        val w = src.width
        val h = src.height
        val stepX = maxOf(1, w / 64)
        val stepY = maxOf(1, h / 64)
        fun add(x: Int, y: Int) {
            val c = src.getPixel(x, y)
            val a = Color.alpha(c) / 255f
            val l = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) * a + 255f * (1f - a)
            sum += l; cnt++
        }
        var x = 0
        while (x < w) { add(x, 0); add(x, h - 1); x += stepX }
        var y = 0
        while (y < h) { add(0, y); add(w - 1, y); y += stepY }
        return cnt > 0 && sum / cnt < 40f
    }

    /** Đưa ảnh về lưới gw×gh theo kiểu [fit]. */
    private fun fitScale(src: Bitmap, gw: Int, gh: Int, fit: Int, darkPaper: Boolean = false): Bitmap = when (fit) {
        FIT_FILL -> cropScale(src, gw, gh)
        FIT_STRETCH -> shrink(src, gw, gh)
        else -> {
            // Toàn bộ ảnh: thu vừa trong lưới, đặt giữa trên nền trắng (nền trắng = giấy, không vẽ).
            val s = minOf(gw.toFloat() / src.width, gh.toFloat() / src.height)
            val iw = (src.width * s).roundToInt().coerceIn(1, gw)
            val ih = (src.height * s).roundToInt().coerceIn(1, gh)
            val inner = shrink(src, iw, ih)
            val out = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            cv.drawColor(if (darkPaper) Color.BLACK else Color.WHITE)
            cv.drawBitmap(inner, (gw - iw) / 2f, (gh - ih) / 2f, null)
            out
        }
    }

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
        return shrink(Bitmap.createBitmap(src, x, y, cw, ch), gw, gh)
    }

    /** Thu nhỏ dần (chia đôi) rồi về đúng w×h để ít răng cưa. */
    private fun shrink(src: Bitmap, w: Int, h: Int): Bitmap {
        var bmp = src
        while (bmp.width >= w * 2 && bmp.height >= h * 2) {
            bmp = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
        }
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}
