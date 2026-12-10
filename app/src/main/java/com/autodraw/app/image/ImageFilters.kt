package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.roundToInt

/**
 * Các hàm xử lý ảnh phụ trợ tách ra từ ImagePlanner: lọc nhiễu, làm nét, đổi màu Lab,
 * gộp đốm nhỏ, nhận nền tối và đưa ảnh về lưới.
 */
internal object ImageFilters {

    /** Preset độc lập tái dựng các nhóm hiệu ứng màu/độ nét có tên trong tài nguyên Builda. */
    internal val PRESET_NAMES = arrayOf(
        "Ảnh gốc",
        "Đen trắng",
        "Sepia ấm",
        "Tăng tương phản",
        "Đảo màu",
        "Khảm điểm ảnh",
        "Làm nét",
        "Dập nổi"
    )

    /** Áp dụng bộ lọc lên bitmap mới; bitmap nguồn không bị thay đổi. */
    internal fun applyPreset(source: Bitmap, preset: Int): Bitmap {
        if (preset !in 1 until PRESET_NAMES.size) return source
        val filtered = when (preset) {
            1 -> applyColorMatrix(source, floatArrayOf(
                0.299f, 0.587f, 0.114f, 0f, 0f,
                0.299f, 0.587f, 0.114f, 0f, 0f,
                0.299f, 0.587f, 0.114f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            ))
            2 -> applyColorMatrix(source, floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            ))
            3 -> applyColorMatrix(source, floatArrayOf(
                1.20f, 0f, 0f, 0f, -25.5f,
                0f, 1.20f, 0f, 0f, -25.5f,
                0f, 0f, 1.20f, 0f, -25.5f,
                0f, 0f, 0f, 1f, 0f
            ))
            4 -> applyColorMatrix(source, floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            ))
            5 -> applyMosaic(source)
            6 -> applyConvolution(source, emboss = false)
            7 -> applyConvolution(source, emboss = true)
            else -> source
        }
        if (filtered !== source) {
            try {
                restorePaperPixels(source, filtered)
            } catch (error: Throwable) {
                filtered.recycle()
                throw error
            }
        }
        return filtered
    }

    private fun applyColorMatrix(source: Bitmap, values: FloatArray): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        return try {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(ColorMatrix(values))
            }
            Canvas(output).drawBitmap(source, 0f, 0f, paint)
            output
        } catch (error: Throwable) {
            output.recycle()
            throw error
        }
    }

    /** Khảm màu theo các ô, tương tự nhóm Mosaic trong tài nguyên bộ lọc. */
    private fun applyMosaic(source: Bitmap): Bitmap {
        val smallWidth = (source.width / 18).coerceAtLeast(1)
        val smallHeight = (source.height / 18).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(source, smallWidth, smallHeight, false)
        return try {
            Bitmap.createScaledBitmap(small, source.width, source.height, false)
        } finally {
            if (small !== source) small.recycle()
        }
    }

    /** Kernel 3×3 kiểu sharpen/emboss, xử lý theo từng hàng để tránh mảng pixel cỡ toàn ảnh. */
    private fun applyConvolution(source: Bitmap, emboss: Boolean): Bitmap {
        val width = source.width
        val height = source.height
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val top = IntArray(width)
        val middle = IntArray(width)
        val bottom = IntArray(width)
        val row = IntArray(width)

        return try {
            for (y in 0 until height) {
                val yTop = (y - 1).coerceAtLeast(0)
                val yBottom = (y + 1).coerceAtMost(height - 1)
                source.getPixels(top, 0, width, 0, yTop, width, 1)
                source.getPixels(middle, 0, width, 0, y, width, 1)
                source.getPixels(bottom, 0, width, 0, yBottom, width, 1)

                for (x in 0 until width) {
                    val xl = (x - 1).coerceAtLeast(0)
                    val xr = (x + 1).coerceAtMost(width - 1)
                    val center = middle[x]
                    val alpha = Color.alpha(center)
                    val red = convolutionChannel(top, middle, bottom, xl, x, xr, 16, emboss)
                    val green = convolutionChannel(top, middle, bottom, xl, x, xr, 8, emboss)
                    val blue = convolutionChannel(top, middle, bottom, xl, x, xr, 0, emboss)
                    row[x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                }
                output.setPixels(row, 0, width, 0, y, width, 1)
            }
            output
        } catch (error: Throwable) {
            output.recycle()
            throw error
        }
    }

    private fun convolutionChannel(
        top: IntArray,
        middle: IntArray,
        bottom: IntArray,
        left: Int,
        center: Int,
        right: Int,
        shift: Int,
        emboss: Boolean
    ): Int {
        val tl = (top[left] ushr shift) and 0xFF
        val tc = (top[center] ushr shift) and 0xFF
        val ml = (middle[left] ushr shift) and 0xFF
        val mc = (middle[center] ushr shift) and 0xFF
        val mr = (middle[right] ushr shift) and 0xFF
        val bc = (bottom[center] ushr shift) and 0xFF
        val br = (bottom[right] ushr shift) and 0xFF
        val value = if (emboss) {
            128 + (-2 * tl - tc - ml + mr + bc + 2 * br)
        } else {
            5 * mc - ml - mr - tc - bc
        }
        return value.coerceIn(0, 255)
    }

    /** Giữ màu giấy tím nhạt #FCF9FD để cơ chế bỏ nền của AutoDraw không bị bộ lọc phá vỡ. */
    private fun restorePaperPixels(source: Bitmap, filtered: Bitmap) {
        val width = source.width
        val sourceRow = IntArray(width)
        val filteredRow = IntArray(width)
        for (y in 0 until source.height) {
            source.getPixels(sourceRow, 0, width, 0, y, width, 1)
            filtered.getPixels(filteredRow, 0, width, 0, y, width, 1)
            var changed = false
            for (x in 0 until width) {
                val pixel = sourceRow[x]
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                if (r >= 225 && g >= 220 && b >= 225 && b >= r && r > g && b - g <= 24) {
                    filteredRow[x] = pixel
                    changed = true
                }
            }
            if (changed) filtered.setPixels(filteredRow, 0, width, 0, y, width, 1)
        }
    }

    internal fun removeSpecks(
        label: IntArray,
        gw: Int,
        gh: Int,
        k: Int,
        maxSize: Int,
        c0: FloatArray,
        c1: FloatArray,
        c2: FloatArray
    ) {
        val n = gw * gh
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        val comp = IntArray(maxSize + 1)
        val votes = IntArray(k + 1)

        fun dist(a: Int, b: Int): Float {
            val d0 = c0[a] - c0[b]
            val d1 = c1[a] - c1[b]
            val d2 = c2[a] - c2[b]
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

                // Giấy chỉ được chọn khi không còn láng giềng nào khác đủ phiếu.
                val dd = if (lab == k) {
                    (maxV - votes[l2]).toFloat()
                } else if (l2 == k) {
                    1e12f - votes[l2]
                } else {
                    dist(lab, l2)
                }

                if (dd < bestD) {
                    bestD = dd
                    best = l2
                }
            }

            if (best >= 0) {
                for (j in 0 until cnt) {
                    label[comp[j]] = best
                }
            }
        }
    }

    /**
     * Lọc song phương bilateral, giữ cạnh sắc.
     */
    internal fun bilateral(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        passes: Int
    ) {
        val rad = 2
        val sigS = 1.6f
        val side = 2 * rad + 1
        val ws = FloatArray(side * side)

        for (dy in -rad..rad) for (dx in -rad..rad) {
                        ws[(dy + rad) * side + dx + rad] =
                Math.exp(
                    (-(dx * dx + dy * dy) / (2.0 * sigS * sigS))
                ).toFloat()
        }

        val lut = FloatArray(3200) { i ->
            Math.exp(
                (-(i * 64.0) / (2.0 * 30.0 * 30.0))
            ).toFloat()
        }

        repeat(passes) {
            val or = r.copyOf()
            val og = g.copyOf()
            val ob = b.copyOf()

            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x

                val cr0 = or[i]
                val cg0 = og[i]
                val cb0 = ob[i]

                var sr = 0f
                var sg = 0f
                var sb = 0f
                var sw = 0f

                for (dy in -rad..rad) {
                    val yy = y + dy
                    if (yy < 0 || yy >= h) continue

                    for (dx in -rad..rad) {
                        val xx = x + dx
                        if (xx < 0 || xx >= w) continue

                        val j = yy * w + xx

                        val d0 = or[j] - cr0
                        val d1 = og[j] - cg0
                        val d2 = ob[j] - cb0

                        val idx = (
                            (d0 * d0 + d1 * d1 + d2 * d2) / 64f
                        ).toInt()

                        val wt =
                            ws[(dy + rad) * side + dx + rad] *
                            (if (idx < 3200) lut[idx] else 0f)

                        sr += or[j] * wt
                        sg += og[j] * wt
                        sb += ob[j] * wt
                        sw += wt
                    }
                }

                if (sw > 0f) {
                    r[i] = sr / sw
                    g[i] = sg / sw
                    b[i] = sb / sw
                }
            }
        }
    }

    internal val LIN = FloatArray(256) { i ->
        val v = i / 255f

        if (v <= 0.04045f) {
            v / 12.92f
        } else {
            Math.pow(
                ((v + 0.055f) / 1.055f).toDouble(),
                2.4
            ).toFloat()
        }
    }

    internal fun labF(t: Float): Float =
        if (t > 0.008856f) {
            Math.cbrt(t.toDouble()).toFloat()
        } else {
            7.787f * t + 16f / 116f
        }

    /**
     * Đổi RGB sang Lab.
     */
    internal fun toLab(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        oL: FloatArray,
        oA: FloatArray,
        oB: FloatArray
    ) {
        for (i in r.indices) {
            val lr = LIN[r[i].roundToInt().coerceIn(0, 255)]
            val lg = LIN[g[i].roundToInt().coerceIn(0, 255)]
            val lb = LIN[b[i].roundToInt().coerceIn(0, 255)]

            val x = (
                0.4124f * lr +
                0.3576f * lg +
                0.1805f * lb
            ) / 0.95047f

            val y =
                0.2126f * lr +
                0.7152f * lg +
                0.0722f * lb

            val z = (
                0.0193f * lr +
                0.1192f * lg +
                0.9505f * lb
            ) / 1.08883f

            val fx = labF(x)
            val fy = labF(y)
            val fz = labF(z)

            oL[i] = 116f * fy - 16f
            oA[i] = 500f * (fx - fy)
            oB[i] = 200f * (fy - fz)
        }
    }

    /**
     * Làm nét ảnh.
     */
    internal fun sharpen(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        amount: Float
    ) {
        fun one(a: FloatArray) {
            val o = a.copyOf()

            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x

                    val avg = (
                        o[i - 1] +
                        o[i + 1] +
                        o[i - w] +
                        o[i + w]
                    ) / 4f

                    a[i] = (
                        o[i] + amount * (o[i] - avg)
                    ).coerceIn(0f, 255f)
                }
            }
        }

        one(r)
        one(g)
        one(b)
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

            val l = (
                0.299f * Color.red(c) +
                0.587f * Color.green(c) +
                0.114f * Color.blue(c)
            ) * a + 255f * (1f - a)

            sum += l
            cnt++
        }

        var x = 0
        while (x < w) {
            add(x, 0)
            add(x, h - 1)
            x += stepX
        }

        var y = 0
        while (y < h) {
            add(0, y)
            add(w - 1, y)
            y += stepY
        }

        return cnt > 0 && sum / cnt < 40f
    }

    /**
     * Đưa ảnh về lưới gw × gh.
     */
    internal fun fitScale(
        src: Bitmap,
        gw: Int,
        gh: Int,
        fit: Int,
        darkPaper: Boolean = false
    ): Bitmap = when (fit) {

        ImagePlanner.FIT_FILL ->
            cropScale(src, gw, gh)

        ImagePlanner.FIT_STRETCH ->
            shrink(src, gw, gh)

        else -> {
            val s = minOf(
                gw.toFloat() / src.width,
                gh.toFloat() / src.height
            )

            val iw = (src.width * s).roundToInt().coerceIn(1, gw)
            val ih = (src.height * s).roundToInt().coerceIn(1, gh)

            val inner = shrink(src, iw, ih)

            val out = Bitmap.createBitmap(
                gw,
                gh,
                Bitmap.Config.ARGB_8888
            )

            val cv = Canvas(out)

            cv.drawColor(
                if (darkPaper) Color.BLACK
                else ImagePlanner.PAPER_PURPLE
            )

            cv.drawBitmap(
                inner,
                (gw - iw) / 2f,
                (gh - ih) / 2f,
                null
            )

            out
        }
    }

    /**
     * Cắt giữa ảnh theo tỉ lệ rồi thu nhỏ.
     */
    internal fun cropScale(
        src: Bitmap,
        gw: Int,
        gh: Int
    ): Bitmap {
        val target = gw.toFloat() / gh
        val srcAspect = src.width.toFloat() / src.height

        var cw = src.width
        var ch = src.height

        if (srcAspect > target) {
            cw = (src.height * target).toInt()
        } else {
            ch = (src.width / target).toInt()
        }

        cw = cw.coerceIn(1, src.width)
        ch = ch.coerceIn(1, src.height)

        val x = (src.width - cw) / 2
        val y = (src.height - ch) / 2

        return shrink(
            Bitmap.createBitmap(src, x, y, cw, ch),
            gw,
            gh
        )
    }

    /**
     * Thu nhỏ dần để giảm răng cưa.
     */
    internal fun shrink(
        src: Bitmap,
        w: Int,
        h: Int
    ): Bitmap {
        var bmp = src

        while (bmp.width >= w * 2 && bmp.height >= h * 2) {
            bmp = Bitmap.createScaledBitmap(
                bmp,
                bmp.width / 2,
                bmp.height / 2,
                true
            )
        }

        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}
