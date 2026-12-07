package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Biến ảnh thành kế hoạch vẽ: cắt giữa theo tỉ lệ canvas, thu về lưới thô, gom màu (k-means),
 * làm mịn nhãn, rồi tạo các nét ngang theo từng hàng cho từng màu (sáng → tối).
 */
object ImagePlanner {
    val GRID_W = intArrayOf(160, 256, 384)
    val COLOR_COUNT = intArrayOf(24, 40, 64)
    val DETAIL_NAMES = arrayOf("Thô", "Vừa", "Mịn")

    /** Cách đặt ảnh vào khung canvas. */
    const val FIT_FILL = 0     // lấp đầy khung, cắt phần thừa ở giữa (mất rìa ảnh)
    const val FIT_WHOLE = 1    // vẽ TOÀN BỘ ảnh, giữ tỉ lệ, phần dư để trống (giấy trắng)
    const val FIT_STRETCH = 2  // vẽ TOÀN BỘ ảnh, kéo giãn kín khung (có thể méo)
    val FIT_NAMES = arrayOf("Lấp đầy (cắt rìa)", "Toàn bộ ảnh (giữ tỉ lệ)", "Kéo giãn kín khung")
    val FIT_SHORT = arrayOf("Cắt", "Toàn bộ", "Giãn")

    /**
     * Thêm một "màu" cuối cùng để viết số [number] bằng bút ở góc trên trái của khung (dùng khi chia ảnh thành
     * nhiều phần, để tự ghép thủ công đúng thứ tự). Màu chữ là đen hoặc trắng, chọn theo nền ở góc đó.
     */
    fun withNumber(plan: Plan, number: Int): Plan {
        val gw = plan.gridW
        val gh = plan.gridH
        val textSize = (gh * 0.075f).coerceAtLeast(14f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            typeface = Typeface.DEFAULT_BOLD
            color = Color.BLACK
        }
        val label = number.toString()
        val margin = maxOf(2, (gw * 0.012f).toInt())
        val bw = minOf(paint.measureText(label).toInt() + 2, gw - margin)
        val bh = minOf((textSize * 1.3f).toInt(), gh - margin)
        if (bw <= 0 || bh <= 0) return plan
        val mask = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        Canvas(mask).drawText(label, 0f, textSize, paint)
        val px = IntArray(bw * bh)
        mask.getPixels(px, 0, bw, 0, 0, bw, bh)
        val segs = ArrayList<Seg>()
        for (y in 0 until bh) {
            var x = 0
            while (x < bw) {
                if (Color.alpha(px[y * bw + x]) >= 128) {
                    var e = x
                    while (e + 1 < bw && Color.alpha(px[y * bw + e + 1]) >= 128) e++
                    segs.add(Seg(margin + y, margin + x, margin + e))
                    x = e + 1
                } else x++
            }
        }
        if (segs.isEmpty()) return plan
        // Độ sáng trung bình của ảnh xem trước ở vùng góc để chọn đen / trắng cho dễ thấy.
        val f = maxOf(1, plan.preview.width / gw)
        var sum = 0f
        var cnt = 0
        for (y in margin until (margin + bh) step 2) for (x in margin until (margin + bw) step 2) {
            val sx = (x * f).coerceIn(0, plan.preview.width - 1)
            val sy = (y * f).coerceIn(0, plan.preview.height - 1)
            val c = plan.preview.getPixel(sx, sy)
            sum += 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
            cnt++
        }
        val dark = cnt > 0 && sum / cnt < 128f
        val col = PlannedColor(if (dark) Color.WHITE else Color.BLACK, 0f, 0f, if (dark) 1f else 0f, segs)
        return Plan(gw, gh, plan.colors + col, plan.preview)
    }

    /** Màu nền "giấy" (không vẽ): tím nhạt độ đậm khoảng 3% = #FCF9FD. Ảnh muốn bỏ nền thì tô nền đúng màu này (1–5% đều được). */
    val PAPER_PURPLE: Int = Color.rgb(252, 249, 253)
    const val PAPER_HEX = "#FCF9FD"

    /** Tím rất nhạt: sắc tím (240°–330°), độ bão hoà khoảng 0,3%–6,5% (tương ứng độ đậm tím 1–5%), còn rất sáng. */
    fun isPaperPurple(h: Float, s: Float, v: Float): Boolean =
        s in 0.003f..0.065f && v >= 0.88f && h in 240f..330f


        /** Chế độ MAX: số màu, độ rộng lưới khi Progressive = 0. */
    const val MAX_COLORS = 128
    const val MAX_GRID_W = 1200

    /** Số phần cho phép khi chia ảnh. */
    val PART_CHOICES = intArrayOf(1, 2, 4, 6, 9, 12, 16)


    /** Chia [parts] phần thành (cột, hàng): ảnh ngang chia nhiều cột hơn, ảnh dọc chia nhiều hàng hơn. */
    fun layout(parts: Int, imageAspect: Float): Pair<Int, Int> {
        val (a, b) = when (parts) {
            2 -> 2 to 1
            4 -> 2 to 2
            6 -> 3 to 2
            9 -> 3 to 3
            12 -> 4 to 3
            16 -> 4 to 4
            else -> 1 to 1
        }
        return if (imageAspect >= 1f) a to b else b to a
    }

    /** Cắt ô thứ [index] (đếm từ trái sang phải, trên xuống dưới) của ảnh chia [cols]×[rows]. */
    fun crop(src: Bitmap, cols: Int, rows: Int, index: Int): Bitmap {
        if (cols * rows <= 1) return src
        val cx = index % cols
        val cy = index / cols
        val x0 = src.width * cx / cols
        val x1 = src.width * (cx + 1) / cols
        val y0 = src.height * cy / rows
        val y1 = src.height * (cy + 1) / rows
        return Bitmap.createBitmap(src, x0, y0, (x1 - x0).coerceAtLeast(1), (y1 - y0).coerceAtLeast(1))
    }

    /** Một nét ngang: hàng [row], từ ô [x0] đến ô [x1] (gồm cả hai). */
    class Seg(val row: Int, val x0: Int, val x1: Int)

    class PlannedColor(val rgb: Int, val h: Float, val s: Float, val v: Float, val segs: List<Seg>)

    class Plan(val gridW: Int, val gridH: Int, val colors: List<PlannedColor>, val preview: Bitmap) {
        val strokeCount: Int get() = colors.sumOf { it.segs.size }
    }
        /** [rows] > 0: lưới có đúng ngần ấy hàng (Progressive); 0: dùng độ rộng lưới theo [detail]. [fit]: xem FIT_*. */
    fun plan(src: Bitmap, canvasAspect: Float, detail: Int, rows: Int = 0, fit: Int = FIT_WHOLE, forceDark: Boolean? = null, maxQuality: Boolean = false): Plan {
        val d = detail.coerceIn(0, 2)
        val gw: Int
        val gh: Int
        if (rows > 0) {
            gh = rows.coerceIn(8, MAX_ROWS)
            gw = (gh * canvasAspect).roundToInt().coerceIn(8, 50000)
        } else {
            gw = if (maxQuality) MAX_GRID_W else GRID_W[d]
            gh = (gw / canvasAspect).roundToInt().coerceIn(8, 50000)
        }
        val k = if (maxQuality) MAX_COLORS else COLOR_COUNT[d]
        val hq = true // luôn dùng đường xử lý chất lượng cao (Lab, k-means++, lọc song phương, làm nét)
        val darkPaper = forceDark ?: ImageFilters.hasDarkBorder(src)
        val grid = ImageFilters.fitScale(src, gw, gh, fit, darkPaper)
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

        // MAX: lấy mẫu gấp đôi rồi gộp 2×2, nhưng nghiêng về điểm tối nhất khi có nét mảnh tối (viền, lông mi, sợi tóc)
        // để nét mảnh không bị phai thành màu trung gian khi thu nhỏ.
        if (hq) {
            val ss = if (n <= 700_000) 3 else 2 // lấy mẫu ss×ss rồi gộp; lưới quá lớn thì giảm để khỏi tràn RAM
            val big = ImageFilters.fitScale(src, gw * ss, gh * ss, fit, darkPaper)
            val bw = gw * ss
            val bp = IntArray(bw * gh * ss)
            big.getPixels(bp, 0, bw, 0, 0, bw, gh * ss)
            val inv = 1f / (ss * ss)
            for (y in 0 until gh) for (x in 0 until gw) {
                var sr = 0f; var sg = 0f; var sb = 0f
                var dl = Float.MAX_VALUE; var dr = 0f; var dg = 0f; var db = 0f
                for (dy in 0 until ss) for (dx in 0 until ss) {
                    val c = bp[(ss * y + dy) * bw + ss * x + dx]
                    val rr = Color.red(c).toFloat(); val gg = Color.green(c).toFloat(); val bb = Color.blue(c).toFloat()
                    sr += rr; sg += gg; sb += bb
                    val l = 0.299f * rr + 0.587f * gg + 0.114f * bb
                    if (l < dl) { dl = l; dr = rr; dg = gg; db = bb }
                }
                val ar = sr * inv; val ag = sg * inv; val ab = sb * inv
                val al = 0.299f * ar + 0.587f * ag + 0.114f * ab
                val t = if (dl < al - 40f) 0.35f else 0f
                val i = y * gw + x
                r[i] = ar + (dr - ar) * t
                g[i] = ag + (dg - ag) * t
                b[i] = ab + (db - ab) * t
                lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            }
        }

        // Khử nhiễu giữ cạnh (2 lượt) trước khi nhận giấy và gom màu.
        if (hq) {
            ImageFilters.bilateral(r, g, b, gw, gh, if (n <= 700_000) 3 else 2)
            for (i in 0 until n) lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
        }

        // Nền "giấy" = màu TÍM rất nhạt (độ đậm 1–5%): nhận ra từng ô ngay từ đầu, không đưa vào gom màu và không vẽ.
        // Màu trắng thật KHÔNG còn là giấy nữa (sẽ được vẽ). Chế độ nền đen vẫn dùng quy tắc nền đen.
        val paperPx = BooleanArray(n)
        if (!darkPaper) {
            val hv = FloatArray(3)
            for (i in 0 until n) {
                Color.RGBToHSV(r[i].roundToInt().coerceIn(0, 255), g[i].roundToInt().coerceIn(0, 255), b[i].roundToInt().coerceIn(0, 255), hv)
                if (isPaperPurple(hv[0], hv[1], hv[2])) paperPx[i] = true
            }
        }

        // MAX: làm nét nhẹ để giữ chữ nhỏ / nét khắc trước khi gom màu.
        if (hq) {
            ImageFilters.sharpen(r, g, b, gw, gh, 0.5f)
            for (i in 0 until n) lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
        }

        // Không gian đo khoảng cách màu: MAX dùng Lab (gần với mắt người hơn), thường dùng RGB.
        val f0: FloatArray
        val f1: FloatArray
        val f2: FloatArray
        if (hq) {
            f0 = FloatArray(n); f1 = FloatArray(n); f2 = FloatArray(n)
            ImageFilters.toLab(r, g, b, f0, f1, f2)
        } else {
            f0 = r; f1 = g; f2 = b
        }

        // k-means chạy trên mẫu con cho nhanh.
        val stepS = maxOf(1, n / 250_000) // lấy mẫu dày hơn để màu hiếm (mắt, môi, viền) không bị bỏ sót
        var sample = (0 until n step stepS).filter { !paperPx[it] }.sortedBy { lum[it] }
        if (sample.isEmpty()) sample = listOf(0) // toàn ảnh là giấy: giữ một mẫu cho đủ điều kiện chạy
        val sn = sample.size
        val c0 = FloatArray(k)
        val c1 = FloatArray(k)
        val c2 = FloatArray(k)
        if (hq) {
            // Chọn k màu xa nhau nhất (max-min) để không bỏ sót màu hiếm như chữ, viền, con dấu.
            val first = sample[sn / 2]
            c0[0] = f0[first]; c1[0] = f1[first]; c2[0] = f2[first]
            val md = FloatArray(sn)
            for (j in 0 until sn) {
                val i = sample[j]
                val d0 = f0[i] - c0[0]; val d1 = f1[i] - c1[0]; val d2 = f2[i] - c2[0]
                md[j] = d0 * d0 + d1 * d1 + d2 * d2
            }
            for (c in 1 until k) {
                var bj = 0
                for (j in 1 until sn) if (md[j] > md[bj]) bj = j
                val i = sample[bj]
                c0[c] = f0[i]; c1[c] = f1[i]; c2[c] = f2[i]
                for (j in 0 until sn) {
                    val q = sample[j]
                    val d0 = f0[q] - c0[c]; val d1 = f1[q] - c1[c]; val d2 = f2[q] - c2[c]
                    val dd = d0 * d0 + d1 * d1 + d2 * d2
                    if (dd < md[j]) md[j] = dd
                }
            }
        } else {
            for (c in 0 until k) {
                val idx = sample[(((c + 0.5f) / k) * sn).toInt().coerceIn(0, sn - 1)]
                c0[c] = f0[idx]; c1[c] = f1[idx]; c2[c] = f2[idx]
            }
        }
        val label = IntArray(n)
        fun assignOne(i: Int) {
            var best = 0
            var bd = Float.MAX_VALUE
            for (c in 0 until k) {
                val d0 = f0[i] - c0[c]
                val d1 = f1[i] - c1[c]
                val d2 = f2[i] - c2[c]
                val dd = d0 * d0 + d1 * d1 + d2 * d2
                if (dd < bd) { bd = dd; best = c }
            }
            label[i] = best
        }
        for (iter in 0 until 60) {
            for (i in sample) assignOne(i)
            val s0 = FloatArray(k)
            val s1 = FloatArray(k)
            val s2 = FloatArray(k)
            val cnt = IntArray(k)
            for (i in sample) {
                val c = label[i]
                s0[c] += f0[i]; s1[c] += f1[i]; s2[c] += f2[i]; cnt[c]++
            }
            var moved = 0f
            for (c in 0 until k) if (cnt[c] > 0) {
                val n0 = s0[c] / cnt[c]; val n1 = s1[c] / cnt[c]; val n2 = s2[c] / cnt[c]
                moved += abs(n0 - c0[c]) + abs(n1 - c1[c]) + abs(n2 - c2[c])
                c0[c] = n0; c1[c] = n1; c2[c] = n2
            }
            if (moved < 0.02f * k) break
        }
        for (i in 0 until n) { if (paperPx[i]) label[i] = k else assignOne(i) } // nhãn k = giấy tím

        // Màu thật của mỗi cụm = trung bình RGB của mọi ô thuộc cụm.
        val cr = FloatArray(k)
        val cg = FloatArray(k)
        val cb = FloatArray(k)
        run {
            val cnt = IntArray(k)
            for (i in 0 until n) {
                val c = label[i]
                if (c == k) continue
                cr[c] += r[i]; cg[c] += g[i]; cb[c] += b[i]; cnt[c]++
            }
            for (c in 0 until k) if (cnt[c] > 0) { cr[c] /= cnt[c]; cg[c] /= cnt[c]; cb[c] /= cnt[c] }
        }

        // Bỏ các đốm nhỏ (≤ 2–3 ô, tính cả chéo nên nét mảnh chéo không bị mất) khỏi ảnh Vừa/Mịn/MAX.
        ImageFilters.removeSpecks(label, gw, gh, k, maxOf(2, gw / 300), c0, c1, c2) // đốm nhỏ hơn mới bỏ: giữ lông mi, sợi tóc, chữ nhỏ

        val smooth = label

        // Thông tin từng cụm màu.
        val hsv = FloatArray(3)
        val count = IntArray(k + 1)
        for (i in 0 until n) count[smooth[i]]++
        class Cluster(val id: Int, val rgb: Int, val h: Float, val s: Float, val v: Float, val lum: Float, val paper: Boolean)
        val clusters = (0..k).filter { count[it] > 0 }.map { c ->
            if (c == k) {
                Cluster(k, PAPER_PURPLE, 285f, 0.016f, 0.99f, 250f, true) // giấy tím: không vẽ
            } else {
                val rgb = Color.rgb(cr[c].roundToInt().coerceIn(0, 255), cg[c].roundToInt().coerceIn(0, 255), cb[c].roundToInt().coerceIn(0, 255))
                Color.colorToHSV(rgb, hsv)
                val l = 0.299f * cr[c] + 0.587f * cg[c] + 0.114f * cb[c]
                Cluster(c, rgb, hsv[0], hsv[1], hsv[2], l, if (darkPaper) hsv[2] <= 0.12f else isPaperPurple(hsv[0], hsv[1], hsv[2]))
            }
        }

        // Xếp LỚP CHỒNG (sáng → tối): mỗi màu tô luôn cả vùng của mọi màu đến SAU nó (các màu đó sẽ phủ lên),
        // nên không còn khe hở trắng giữa các nét, nét dài liền hơn, và chỉ ô thuộc màu tối hơn mới đè lên.
        // Ô giấy (không vẽ) không thuộc lớp nào.
        val drawn = clusters.filter { !it.paper }.sortedByDescending { it.lum }
        val order = IntArray(k + 1) { -1 }
        for (j in drawn.indices) order[drawn[j].id] = j
        val layerSegs = Array(drawn.size) { ArrayList<Seg>() }
        for (y in 0 until gh) {
            val base = y * gw
            for (j in drawn.indices) {
                var x = 0
                while (x < gw) {
                    if (order[smooth[base + x]] >= j) {
                        var e = x
                        while (e + 1 < gw && order[smooth[base + e + 1]] >= j) e++
                        layerSegs[j].add(Seg(y, x, e))
                        x = e + 1
                    } else x++
                }
            }
        }
        val planned = drawn.mapIndexed { j, cl -> PlannedColor(cl.rgb, cl.h, cl.s, cl.v, layerSegs[j]) }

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

    /** Trần số hàng chỉ để khỏi tràn RAM (đã bỏ giới hạn theo chiều cao canvas: hàng mảnh hơn 1 px vẫn được vẽ). */
    const val MAX_ROWS = 1800

    /**
     * Đổi giá trị Progressive thành số hàng dùng thật: 0 = tự động (trả 0), còn lại chỉ bị chặn bởi [MAX_ROWS].
     * Tham số chiều cao canvas giữ lại cho tương thích nhưng không còn dùng để chặn.
     */
    @Suppress("UNUSED_PARAMETER")
    fun effectiveRows(progressive: Int, canvasHeightPx: Float): Int =
        if (progressive <= 0) 0 else minOf(progressive, MAX_ROWS).coerceAtLeast(8)

    /** Viền ảnh gần như đen (logo trắng trên nền đen): coi nền đen là giấy (không vẽ), còn màu sáng thì vẽ. */
    fun isDarkBackground(src: Bitmap): Boolean = ImageFilters.hasDarkBorder(src)

}
package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlin.math.roundToInt

/**
 * Các hàm xử lý ảnh phụ trợ tách ra từ ImagePlanner: lọc nhiễu, làm nét, đổi màu Lab,
 * gộp đốm nhỏ, nhận nền tối và đưa ảnh về lưới.
 */
internal object ImageFilters {
    /**
     * Gộp các đốm nhỏ (cụm cùng nhãn nối nhau theo 8 hướng, ≤ [maxSize] ô) vào nhãn láng giềng GẦN MÀU NHẤT
     * (không chỉ theo số phiếu), nên đốm không bị đổi sang màu lệch hẳn. Nhãn 0..[k] (k = giấy tím).
     * Nét mảnh dài hoặc chéo vẫn là một cụm lớn nên được giữ.
     */
    internal fun removeSpecks(
        label: IntArray, gw: Int, gh: Int, k: Int, maxSize: Int,
        c0: FloatArray, c1: FloatArray, c2: FloatArray
    ) {
        val n = gw * gh
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        val comp = IntArray(maxSize + 1)
        val votes = IntArray(k + 1)
        fun dist(a: Int, b: Int): Float {
            val d0 = c0[a] - c0[b]; val d1 = c1[a] - c1[b]; val d2 = c2[a] - c2[b]
            return d0 * d0 + d1 * d1 + d2 * d2
        }
        for (start in 0 until n) {
            if (seen[start]) continue
            val lab = label[start]
            var sp = 0
            var cnt = 0
            stack[sp++] = start
            seen[start] = true
            while (sp > 0) {
                val cur = stack[--sp]
                if (cnt <= maxSize) comp[cnt] = cur
                cnt++
                val cx = cur % gw
                val cy = cur / gw
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = cx + dx
                    val ny = cy + dy
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                    val ni = ny * gw + nx
                    if (!seen[ni] && label[ni] == lab) {
                        seen[ni] = true
                        stack[sp++] = ni
                    }
                }
            }
            if (cnt > maxSize) continue
            votes.fill(0)
            var maxV = 0
            for (j in 0 until cnt) {
                val cx = comp[j] % gw
                val cy = comp[j] / gw
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = cx + dx
                    val ny = cy + dy
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                    val l2 = label[ny * gw + nx]
                    if (l2 != lab) {
                        votes[l2]++
                        if (votes[l2] > maxV) maxV = votes[l2]
                    }
                }
            }
            if (maxV == 0) continue
            var best = -1
            var bestD = Float.MAX_VALUE
            for (l2 in 0..k) {
                if (votes[l2] == 0 || votes[l2] * 4 < maxV) continue
                // giấy (nhãn k) chỉ được chọn khi không còn láng giềng nào khác đủ phiếu
                val dd = if (lab == k) (maxV - votes[l2]).toFloat()
                else if (l2 == k) 1e12f - votes[l2]
                else dist(lab, l2)
                if (dd < bestD) { bestD = dd; best = l2 }
            }
            if (best >= 0) for (j in 0 until cnt) label[comp[j]] = best
        }
    }

    /**
     * Lọc song phương (bilateral) giữ cạnh: san phẳng nhiễu / hạt trong vùng cùng màu nhưng GIỮ nguyên cạnh sắc
     * (chữ, viền, nét mảnh). Làm trước khi gom màu để ít đốm lạ hơn.
     */
    internal fun bilateral(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int, passes: Int) {
        val rad = 2
        val sigS = 1.6f
        val side = 2 * rad + 1
        val ws = FloatArray(side * side)
        for (dy in -rad..rad) for (dx in -rad..rad) {
            ws[(dy + rad) * side + dx + rad] = Math.exp((-(dx * dx + dy * dy) / (2.0 * sigS * sigS))).toFloat()
        }
        // Bảng exp theo khoảng cách màu bình phương (bước 64) để khỏi gọi exp cho mỗi điểm.
        val lut = FloatArray(3200) { i -> Math.exp((-(i * 64.0) / (2.0 * 30.0 * 30.0))).toFloat() }
        repeat(passes) {
            val or = r.copyOf(); val og = g.copyOf(); val ob = b.copyOf()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val cr0 = or[i]; val cg0 = og[i]; val cb0 = ob[i]
                var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                for (dy in -rad..rad) {
                    val yy = y + dy
                    if (yy < 0 || yy >= h) continue
                    for (dx in -rad..rad) {
                        val xx = x + dx
                        if (xx < 0 || xx >= w) continue
                        val j = yy * w + xx
                        val d0 = or[j] - cr0; val d1 = og[j] - cg0; val d2 = ob[j] - cb0
                        val idx = ((d0 * d0 + d1 * d1 + d2 * d2) / 64f).toInt()
                        val wt = ws[(dy + rad) * side + dx + rad] * (if (idx < 3200) lut[idx] else 0f)
                        sr += or[j] * wt; sg += og[j] * wt; sb += ob[j] * wt; sw += wt
                    }
                }
                if (sw > 0f) { r[i] = sr / sw; g[i] = sg / sw; b[i] = sb / sw }
            }
        }
    }

    internal val LIN = FloatArray(256) { i ->
        val v = i / 255f
        if (v <= 0.04045f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
    }

    internal fun labF(t: Float): Float =
        if (t > 0.008856f) Math.cbrt(t.toDouble()).toFloat() else 7.787f * t + 16f / 116f

    /** Đổi RGB (0..255) sang Lab để so màu theo cảm nhận của mắt. */
    internal fun toLab(r: FloatArray, g: FloatArray, b: FloatArray, oL: FloatArray, oA: FloatArray, oB: FloatArray) {
        for (i in r.indices) {
            val lr = LIN[r[i].roundToInt().coerceIn(0, 255)]
            val lg = LIN[g[i].roundToInt().coerceIn(0, 255)]
            val lb = LIN[b[i].roundToInt().coerceIn(0, 255)]
            val x = (0.4124f * lr + 0.3576f * lg + 0.1805f * lb) / 0.95047f
            val y = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
            val z = (0.0193f * lr + 0.1192f * lg + 0.9505f * lb) / 1.08883f
            val fx = labF(x); val fy = labF(y); val fz = labF(z)
            oL[i] = 116f * fy - 16f
            oA[i] = 500f * (fx - fy)
            oB[i] = 200f * (fy - fz)
        }
    }

    /** Làm nét kiểu unsharp mask 4 láng giềng, giữ chữ nhỏ và nét khắc. */
    internal fun sharpen(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int, amount: Float) {
        fun one(a: FloatArray) {
            val o = a.copyOf()
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                val avg = (o[i - 1] + o[i + 1] + o[i - w] + o[i + w]) / 4f
                a[i] = (o[i] + amount * (o[i] - avg)).coerceIn(0f, 255f)
            }
        }
        one(r); one(g); one(b)
    }

    internal fun hasDarkBorder(src: Bitmap): Boolean {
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
    internal fun fitScale(src: Bitmap, gw: Int, gh: Int, fit: Int, darkPaper: Boolean = false): Bitmap = when (fit) {
        ImagePlanner.FIT_FILL -> cropScale(src, gw, gh)
        ImagePlanner.FIT_STRETCH -> shrink(src, gw, gh)
        else -> {
            // Toàn bộ ảnh: thu vừa trong lưới, đặt giữa trên nền trắng (nền trắng = giấy, không vẽ).
            val s = minOf(gw.toFloat() / src.width, gh.toFloat() / src.height)
            val iw = (src.width * s).roundToInt().coerceIn(1, gw)
            val ih = (src.height * s).roundToInt().coerceIn(1, gh)
            val inner = shrink(src, iw, ih)
            val out = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            cv.drawColor(if (darkPaper) Color.BLACK else ImagePlanner.PAPER_PURPLE)
            cv.drawBitmap(inner, (gw - iw) / 2f, (gh - ih) / 2f, null)
            out
        }
    }

    /** Cắt giữa theo tỉ lệ gw:gh rồi thu nhỏ dần để ít răng cưa. */
    internal fun cropScale(src: Bitmap, gw: Int, gh: Int): Bitmap {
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
    internal fun shrink(src: Bitmap, w: Int, h: Int): Bitmap {
        var bmp = src
        while (bmp.width >= w * 2 && bmp.height >= h * 2) {
            bmp = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
        }
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}
