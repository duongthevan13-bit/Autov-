package com.autodraw.app.image

import android.content.Context
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Phân tích và làm rõ ảnh trước khi gom màu, rồi dò nét viền để vẽ đè lên cuối cùng.
 * Mọi bước chạy trên lưới thô (gw x gh) của ImagePlanner nên nhẹ và chạy hoàn toàn offline.
 *
 *  - enhance(): sáng hơn, dịu tương phản, giảm bão hoà nhẹ và khử nhiễu vùng phẳng.
 *  - edgeMask(): dò cạnh Sobel, làm mảnh (non-max suppression), lọc hai ngưỡng (hysteresis), bỏ nét lẻ.
 *  - edgeSegs(): đổi mặt nạ cạnh thành các đoạn ngang để DrawPlan nối thành nét liền.
 */
object ImageAnalyzer {
    const val OFF = 0
    const val ENHANCE = 1
    const val ENHANCE_OUTLINE = 2

    val LEVEL_NAMES = arrayOf("Tắt", "Làm rõ ảnh", "Làm rõ + viền nét")

    /** Mức đang dùng; mặc định bật đầy đủ. MainActivity đọc lại từ cài đặt khi mở app. */
    @Volatile
    var level: Int = ENHANCE_OUTLINE

    fun load(ctx: Context) {
        level = ImageStore.smart(ctx)
        SubjectMask.mode = ImageStore.subject(ctx)
        ImagePlanner.skipPaper = ImageStore.paperSkip(ctx)
        ImagePlanner.pixelGrid = ImageStore.pixelGrid(ctx)
    }

    /** Màu nét viền: xanh navy đậm như nét viền của ảnh gốc, V vẫn đủ thấp để DrawPlan chọn bút viền. */
    val OUTLINE_RGB: Int = Color.rgb(50, 46, 78)

    fun outlineColor(
        segs: List<ImagePlanner.Seg>,
        lines: List<ImagePlanner.Line> = emptyList(),
        rgb: Int = OUTLINE_RGB
    ): ImagePlanner.PlannedColor {
        val hsv = FloatArray(3)
        Color.colorToHSV(rgb, hsv)
        return ImagePlanner.PlannedColor(rgb, hsv[0], hsv[1], hsv[2], segs, lines, true)
    }

    // ------------------------------------------------------------------
    // Làm rõ ảnh
    // ------------------------------------------------------------------

    /**
     * Làm dịu và làm sáng ảnh tại chỗ trên các mảng r, g, b (0..255). Điểm ảnh trong [skip] (giấy nền) giữ nguyên.
     * Mục tiêu là giống ảnh gốc: sáng hơn khoảng 15%, giảm tương phản 15%, giảm bão hoà 5%,
     * khử nhiễu vùng phẳng thêm 25%, giữ nguyên cạnh.
     */
    fun enhance(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        skip: BooleanArray
    ) {
        val n = w * h
        val hist = IntArray(256)
        var cnt = 0
        var lumSum = 0f
        var chromaSum = 0f

        for (i in 0 until n) {
            if (skip[i]) continue
            val l = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            hist[l.toInt().coerceIn(0, 255)]++
            cnt++
            lumSum += l
            chromaSum += max(r[i], max(g[i], b[i])) - min(r[i], min(g[i], b[i]))
        }
        if (cnt < 64) return

        val lo = percentile(hist, cnt, 0.005f)
        val hi = percentile(hist, cnt, 0.995f)
        val range = hi - lo
        val meanLum = lumSum / cnt / 255f
        val meanChroma = chromaSum / cnt / 255f

        // Kéo giãn nhẹ nếu ảnh bị xám, rồi gamma để sáng hơn (vùng tối được nâng nhiều hơn vùng sáng).
        val gain = if (range in 40f..235f) min(255f / range, 1.25f) else 1f
        val base = if (gain > 1f) max(0f, hi - 255f / gain) else 0f // giữ trắng vẫn là trắng
        var gamma = 0.9f
        if (meanLum in 0.05f..0.33f) {
            gamma = min(gamma, (ln(0.42f) / ln(meanLum)).coerceIn(0.6f, 1f))
        }
        val lut = FloatArray(256) { v ->
            var s = ((v - base) * gain).coerceIn(0f, 255f)
            s = 255f * (s / 255f).pow(gamma)
            // Giữ nguyên tương phản để vùng tối/bóng đổ không bị nhạt đi.
            s
        }
        for (i in 0 until n) {
            if (skip[i]) continue
            r[i] = lut[r[i].roundToInt().coerceIn(0, 255)]
            g[i] = lut[g[i].roundToInt().coerceIn(0, 255)]
            b[i] = lut[b[i].roundToInt().coerceIn(0, 255)]
        }

        // Khử nhiễu thêm: chỉ trộn với điểm lân cận ở vùng phẳng, vùng có cạnh giữ nguyên.
        val lum = FloatArray(n)
        for (i in 0 until n) lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
        val blur = boxBlur(lum, w, h, 1)
        for (i in 0 until n) {
            if (skip[i]) continue
            val d = blur[i] - lum[i]
            if (abs(d) < 14f) {
                val shift = d * 0.25f
                r[i] += shift
                g[i] += shift
                b[i] += shift
            }
        }

        // Tăng bão hoà nhẹ 4% để màu pastel trong trẻo, không bị xám (ảnh đen trắng thì giữ nguyên).
        val satK = if (meanChroma < 0.04f) 1f else 1.04f
        for (i in 0 until n) {
            if (skip[i]) continue
            val gray = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            r[i] = (gray + (r[i] - gray) * satK).coerceIn(0f, 255f)
            g[i] = (gray + (g[i] - gray) * satK).coerceIn(0f, 255f)
            b[i] = (gray + (b[i] - gray) * satK).coerceIn(0f, 255f)
        }
    }

    private fun percentile(hist: IntArray, total: Int, p: Float): Float {
        val target = (total * p).toInt()
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return i.toFloat()
        }
        return 255f
    }

    internal fun boxBlur(src: FloatArray, w: Int, h: Int, rad: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        val d = (2 * rad + 1).toFloat()

        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (x in -rad..rad) sum += src[row + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / d
                sum += src[row + min(x + rad + 1, w - 1)] - src[row + max(x - rad, 0)]
            }
        }

        for (x in 0 until w) {
            var sum = 0f
            for (y in -rad..rad) sum += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / d
                sum += tmp[min(y + rad + 1, h - 1) * w + x] - tmp[max(y - rad, 0) * w + x]
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // Dò nét viền
    // ------------------------------------------------------------------

    /**
     * Trả về mặt nạ các điểm nằm trên cạnh rõ của ảnh (mảnh 1 điểm), hoặc null nếu gần như không có cạnh.
     * [lum] là độ sáng 0..255 của lưới; điểm trong [paper] không được coi là cạnh riêng.
     */
    fun edgeMask(lum: FloatArray, w: Int, h: Int, paper: BooleanArray): BooleanArray? {
        if (w < 8 || h < 8) return null
        val n = w * h
        val mag = FloatArray(n)
        val dir = ByteArray(n)

        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val p00 = lum[i - w - 1]
                val p01 = lum[i - w]
                val p02 = lum[i - w + 1]
                val p10 = lum[i - 1]
                val p12 = lum[i + 1]
                val p20 = lum[i + w - 1]
                val p21 = lum[i + w]
                val p22 = lum[i + w + 1]

                val gx = (p02 + 2f * p12 + p22) - (p00 + 2f * p10 + p20)
                val gy = (p20 + 2f * p21 + p22) - (p00 + 2f * p01 + p02)
                mag[i] = sqrt(gx * gx + gy * gy)

                val ax = abs(gx)
                val ay = abs(gy)
                dir[i] = when {
                    ay <= ax * 0.4142f -> 0
                    ay >= ax * 2.4142f -> 1
                    gx * gy > 0f -> 2
                    else -> 3
                }.toByte()
            }
        }

        // Làm mảnh: chỉ giữ điểm lớn nhất theo hướng gradient.
        val nms = FloatArray(n)
        var maxMag = 0f
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val m = mag[i]
                if (m <= 0f) continue
                val a: Float
                val c: Float
                when (dir[i].toInt()) {
                    0 -> { a = mag[i - 1]; c = mag[i + 1] }
                    1 -> { a = mag[i - w]; c = mag[i + w] }
                    2 -> { a = mag[i - w - 1]; c = mag[i + w + 1] }
                    else -> { a = mag[i - w + 1]; c = mag[i + w - 1] }
                }
                if (m >= a && m >= c) {
                    nms[i] = m
                    if (m > maxMag) maxMag = m
                }
            }
        }
        if (maxMag < 100f) return null

        // Ngưỡng theo phân bố độ mạnh cạnh; nếu quá nhiều cạnh (ảnh nhiều hoạ tiết) thì nâng ngưỡng.
        val bins = IntArray(256)
        var nz = 0
        for (i in 0 until n) {
            if (nms[i] > 0f) {
                bins[(nms[i] / maxMag * 255f).toInt().coerceIn(0, 255)]++
                nz++
            }
        }
        if (nz == 0) return null

        var pct = 0.95f
        var result: BooleanArray? = null
        for (attempt in 0 until 3) {
            val target = (nz * pct).toInt()
            var acc = 0
            var bi = 0
            while (bi < 255) {
                acc += bins[bi]
                if (acc > target) break
                bi++
            }
            val hiT = max(bi / 255f * maxMag, 110f)
            val loT = max(hiT * 0.5f, 55f)
            val mask = hysteresis(nms, w, h, hiT, loT, paper)
            // Chỉ giữ cạnh có một bên đủ tối (nét viền thật); ranh giới giữa hai mảng pastel sáng không thành viền.
            keepDarkEdges(mask, lum, w, h, 175f)
            removeSmall(mask, w, h, max(5, w / 48))
            result = mask
            var edgeCount = 0
            for (i in 0 until n) if (mask[i]) edgeCount++
            if (edgeCount <= n * 0.05f) break
            pct = min(pct + 0.04f, 0.98f)
        }
        return result
    }

    private fun hysteresis(
        nms: FloatArray,
        w: Int,
        h: Int,
        hiT: Float,
        loT: Float,
        paper: BooleanArray
    ): BooleanArray {
        val n = w * h
        val mask = BooleanArray(n)
        val stack = IntArray(n)
        var sp = 0

        for (i in 0 until n) {
            if (nms[i] >= hiT && !paper[i]) {
                mask[i] = true
                stack[sp++] = i
            }
        }

        while (sp > 0) {
            val i = stack[--sp]
            val x = i % w
            val y = i / w
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (!mask[j] && nms[j] >= loT && !paper[j]) {
                        mask[j] = true
                        stack[sp++] = j
                    }
                }
            }
        }
        return mask
    }

    private fun keepDarkEdges(mask: BooleanArray, lum: FloatArray, w: Int, h: Int, thr: Float) {
        val drop = ArrayList<Int>()
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!mask[i]) continue
                var mn = Float.MAX_VALUE
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val l = lum[ny * w + nx]
                    if (l < mn) mn = l
                }
                if (mn > thr) drop.add(i)
            }
        }
        for (i in drop) mask[i] = false
    }

    /** Xoá các cụm cạnh nhỏ (nhiễu) có ít hơn [minSize] điểm, nối theo 8 hướng. */
    private fun removeSmall(mask: BooleanArray, w: Int, h: Int, minSize: Int) {
        val n = w * h
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        val comp = IntArray(n)

        for (s in 0 until n) {
            if (!mask[s] || seen[s]) continue
            var sp = 0
            var cn = 0
            stack[sp++] = s
            seen[s] = true

            while (sp > 0) {
                val i = stack[--sp]
                comp[cn++] = i
                val x = i % w
                val y = i / w
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                        val j = ny * w + nx
                        if (mask[j] && !seen[j]) {
                            seen[j] = true
                            stack[sp++] = j
                        }
                    }
                }
            }

            if (cn < minSize) {
                for (k in 0 until cn) mask[comp[k]] = false
            }
        }
    }

    /**
     * Đổi mặt nạ cạnh thành các đoạn ngang. Mỗi điểm cạnh được nới thêm 1 ô sang phải để các
     * đường chéo vẫn chồng lên nhau giữa hai hàng liền kề, nhờ vậy DrawPlan nối được thành nét liền.
     */
    fun edgeSegs(mask: BooleanArray, w: Int, h: Int): List<ImagePlanner.Seg> {
        val segs = ArrayList<ImagePlanner.Seg>()
        for (y in 0 until h) {
            val base = y * w
            var x = 0
            while (x < w) {
                if (mask[base + x] || (x > 0 && mask[base + x - 1])) {
                    var e = x
                    while (e + 1 < w && (mask[base + e + 1] || mask[base + e])) e++
                    segs.add(ImagePlanner.Seg(y, x, e))
                    x = e + 1
                } else x++
            }
        }
        return segs
    }
}
