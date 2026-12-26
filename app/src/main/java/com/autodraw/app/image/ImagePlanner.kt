package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Biến ảnh thành kế hoạch vẽ: cắt giữa theo tỉ lệ canvas, thu về lưới thô, gom màu (k-means),
 * làm mịn nhãn, rồi tạo các nét ngang theo từng hàng cho từng màu (sáng → tối).
 */
object ImagePlanner {
    val GRID_W = intArrayOf(160, 256, 384)
    val COLOR_COUNT = intArrayOf(24, 40, 64)
    val DETAIL_NAMES = arrayOf("Thô", "Vừa", "Mịn")

    /** Cách đặt ảnh vào khung canvas. */
    const val FIT_FILL = 0
    const val FIT_WHOLE = 1
    const val FIT_STRETCH = 2
    val FIT_NAMES = arrayOf("Lấp đầy (cắt rìa)", "Toàn bộ ảnh (giữ tỉ lệ)", "Kéo giãn kín khung")
    val FIT_SHORT = arrayOf("Cắt", "Toàn bộ", "Giãn")

    /**
     * Thêm số thứ tự vào góc ảnh khi chia thành nhiều phần.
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

        val f = maxOf(1, plan.preview.width / gw)
        var sum = 0f
        var cnt = 0

        for (y in margin until (margin + bh) step 2) {
            for (x in margin until (margin + bw) step 2) {
                val sx = (x * f).coerceIn(0, plan.preview.width - 1)
                val sy = (y * f).coerceIn(0, plan.preview.height - 1)
                val c = plan.preview.getPixel(sx, sy)
                sum += 0.299f * Color.red(c) +
                    0.587f * Color.green(c) +
                    0.114f * Color.blue(c)
                cnt++
            }
        }

        val dark = cnt > 0 && sum / cnt < 128f
        val col = PlannedColor(
            if (dark) Color.WHITE else Color.BLACK,
            0f,
            0f,
            if (dark) 1f else 0f,
            segs
        )

        return Plan(gw, gh, plan.colors + col, plan.preview)
    }

    /** Màu nền giấy. */
    val PAPER_PURPLE: Int = Color.rgb(252, 249, 253)
    const val PAPER_HEX = "#FCF9FD"

    /**
     * Bật thì màu tím rất nhạt kiểu #FCF9FD (và phần PNG trong suốt) được coi là giấy, không vẽ.
     * Tắt thì mọi màu, kể cả trắng và tím nhạt, đều được vẽ. Người dùng bật bằng ô vuông trên màn hình chính.
     */
    @Volatile
    var skipPaper: Boolean = false

    /** Vẽ pixel: số ô theo chiều ngang (0 = tắt). */
    var pixelGrid: Int = 0

    /** Khoảng màu giấy hẹp (độ đậm 1–5%, sắc tím) để các vùng trắng hồng hoặc trắng xanh vẫn được vẽ. */
    fun isPaperPurple(h: Float, s: Float, v: Float): Boolean =
        s in 0.008f..0.055f && v >= 0.9f && h in 265f..310f

    /** Khoảng cách Lab dưới mức này thì hai cụm màu được gộp làm một. */
    const val MERGE_LAB_DIST = 3.5f

    const val MAX_COLORS = 128
    /** Số màu tối đa khi tắt gộp màu (chế độ vẽ sát ảnh gốc). */
    const val NO_MERGE_MAX_COLORS = 256
    const val MAX_GRID_W = 1200

    val PART_CHOICES = intArrayOf(1, 2, 4, 6, 9, 12, 16)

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

    fun crop(src: Bitmap, cols: Int, rows: Int, index: Int): Bitmap {
        if (cols * rows <= 1) return src
        val cx = index % cols
        val cy = index / cols
        val x0 = src.width * cx / cols
        val x1 = src.width * (cx + 1) / cols
        val y0 = src.height * cy / rows
        val y1 = src.height * (cy + 1) / rows

        return Bitmap.createBitmap(
            src,
            x0,
            y0,
            (x1 - x0).coerceAtLeast(1),
            (y1 - y0).coerceAtLeast(1)
        )
    }

    class Seg(val row: Int, val x0: Int, val x1: Int)

    /** Một nét cong liền mạch: dãy x0,y0,x1,y1,... theo ô lưới (tâm ô = x + 0.5). */
    class Line(val xy: FloatArray)

    class PlannedColor(
        val rgb: Int,
        val h: Float,
        val s: Float,
        val v: Float,
        val segs: List<Seg>,
        /** Nét viền dạng đường cong; chỉ có ở màu viền ([isOutline]). */
        val lines: List<Line> = emptyList(),
        val isOutline: Boolean = false
    )

    class Plan(
        val gridW: Int,
        val gridH: Int,
        val colors: List<PlannedColor>,
        val preview: Bitmap
    ) {
        val strokeCount: Int
            get() = colors.sumOf { if (it.isOutline) it.lines.size else it.segs.size }
    }

    fun plan(
        src: Bitmap,
        canvasAspect: Float,
        detail: Int,
        rows: Int = 0,
        fit: Int = FIT_WHOLE,
        forceDark: Boolean? = null,
        maxQuality: Boolean = false,
        maxRamMb: Int = 64,
        ultraRows: Boolean = maxQuality && maxRamMb > MAX_RAM_FOR_ULTRA_ROWS_MB,
        paperSkip: Boolean = skipPaper,
        smart: Int = ImageAnalyzer.level,
        subject: Int = SubjectMask.mode,
        /**
         * true (mặc định): gộp các cụm màu gần giống nhau làm một, ảnh gọn và vẽ nhanh hơn.
         * false: giữ riêng từng cụm màu và tăng số màu lên, vẽ sát ảnh gốc hơn nhưng vẽ lâu hơn nhiều
         * vì mỗi màu phải đổi H/S/V riêng trên HiPaint.
         */
        mergeColors: Boolean = true
    ): Plan {
        // Vẽ pixel không thêm nét viền.
        val smartLevel = if (pixelGrid > 0) 0 else smart.coerceIn(0, 2)
        // Bỏ nền tím và trong suốt chỉ có tác dụng khi đang chọn mức Bỏ nền.
        val usePaper = paperSkip && subject == SubjectMask.REMOVE
        val d = detail.coerceIn(0, 2)
        var targetGw: Int
        var targetGh: Int

        if (rows > 0) {
            val rowLimit = when {
                !maxQuality -> NORMAL_MAX_ROWS
                ultraRows -> ULTRA_MAX_ROWS
                else -> MAX_ROWS
            }
            targetGh = rows.coerceIn(8, rowLimit)
            targetGw = (targetGh * canvasAspect).roundToInt().coerceIn(8, 50000)
        } else {
            targetGw = if (maxQuality) MAX_GRID_W else GRID_W[d]
            targetGh = (targetGw / canvasAspect).roundToInt().coerceIn(8, 50000)
        }

        // MAX dùng ngân sách người dùng chọn, nhưng không vượt quá phần heap
        // hiện còn khả dụng. Dự trù 256 byte/ô cho bitmap, mảng màu, Lab,
        // lấy mẫu, lọc và các mảng tạm để tránh OOM khi ảnh lớn.
        val maxBudgetMb = if (maxQuality) effectiveRamBudgetMb(maxRamMb) else 0
        if (maxQuality) {
            val budgetBytes = maxBudgetMb.toLong() * 1024L * 1024L
            val maxCells = (budgetBytes / MAX_BYTES_PER_CELL).coerceAtLeast(64L)
            val wantedCells = targetGw.toLong() * targetGh.toLong()
            if (wantedCells > maxCells) {
                val scale = sqrt(maxCells.toDouble() / wantedCells.toDouble())
                targetGw = (targetGw * scale).roundToInt().coerceAtLeast(8)
                targetGh = (targetGh * scale).roundToInt().coerceAtLeast(8)
                while (targetGw.toLong() * targetGh.toLong() > maxCells) {
                    if (targetGw >= targetGh && targetGw > 8) targetGw-- else if (targetGh > 8) targetGh-- else break
                }
            }
        }

        val gw = if (pixelGrid > 0) pixelGrid else targetGw
        val gh = if (pixelGrid > 0) (pixelGrid / canvasAspect).roundToInt().coerceAtLeast(8) else targetGh
        // Máy ít RAM dùng ít cụm màu hơn; máy có ngân sách lớn phân biệt màu tốt hơn.
        val baseK = if (pixelGrid > 0) 16 else if (maxQuality) maxColorsForBudget(maxBudgetMb) else COLOR_COUNT[d]
        // Không gộp màu: không có bước gộp để giảm bớt số cụm, nên tăng số cụm ban đầu lên
        // để nhiều sắc độ gần nhau vẫn được tách ra thay vì bị k-means gom chung ngay từ đầu.
        val k = if (mergeColors || pixelGrid > 0) baseK else minOf(NO_MERGE_MAX_COLORS, baseK * 2)
        // Giữ nguyên chuỗi lọc hiện có ở cả hai chế độ; MAX tăng độ phân giải và số màu.
        val hq = true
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

        if (hq) {
            // MAX điều chỉnh supersampling theo RAM thực sự còn cấp phát được.
            // Chế độ thường giữ nguyên mức lấy mẫu cũ.
            val ss = if (!maxQuality) {
                if (n <= 700_000) 3 else 2
            } else when {
                maxBudgetMb >= 512 -> 3
                maxBudgetMb >= 128 -> 2
                else -> 1
            }
            val big = ImageFilters.fitScale(src, gw * ss, gh * ss, fit, darkPaper)
            val bw = gw * ss
            val bp = IntArray(bw * gh * ss)
            big.getPixels(bp, 0, bw, 0, 0, bw, gh * ss)
            val inv = 1f / (ss * ss)

            for (y in 0 until gh) {
                for (x in 0 until gw) {
                    var sr = 0f
                    var sg = 0f
                    var sb = 0f
                    var dl = Float.MAX_VALUE
                    var dr = 0f
                    var dg = 0f
                    var db = 0f

                    for (dy in 0 until ss) {
                        for (dx in 0 until ss) {
                            val c = bp[(ss * y + dy) * bw + ss * x + dx]
                            val rr = Color.red(c).toFloat()
                            val gg = Color.green(c).toFloat()
                            val bb = Color.blue(c).toFloat()

                            sr += rr
                            sg += gg
                            sb += bb

                            val l = 0.299f * rr + 0.587f * gg + 0.114f * bb
                            if (l < dl) {
                                dl = l
                                dr = rr
                                dg = gg
                                db = bb
                            }
                        }
                    }

                    val ar = sr * inv
                    val ag = sg * inv
                    val ab = sb * inv
                    val al = 0.299f * ar + 0.587f * ag + 0.114f * ab
                    val t = if (dl < al - 40f) 0.35f else 0f
                    val i = y * gw + x

                    r[i] = ar + (dr - ar) * t
                    g[i] = ag + (dg - ag) * t
                    b[i] = ab + (db - ab) * t
                    lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
                }
            }
        }

        if (hq) {
            val bilateralPasses = if (!maxQuality) {
                if (n <= 700_000) 3 else 2
            } else when {
                maxBudgetMb >= 512 -> 3
                maxBudgetMb >= 128 -> 2
                else -> 1
            }
            ImageFilters.bilateral(r, g, b, gw, gh, bilateralPasses)
            for (i in 0 until n) {
                lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            }
        }

        val paperPx = BooleanArray(n)

        if (!darkPaper && usePaper) {
            val hv = FloatArray(3)
            for (i in 0 until n) {
                Color.RGBToHSV(
                    r[i].roundToInt().coerceIn(0, 255),
                    g[i].roundToInt().coerceIn(0, 255),
                    b[i].roundToInt().coerceIn(0, 255),
                    hv
                )
                if (isPaperPurple(hv[0], hv[1], hv[2])) {
                    paperPx[i] = true
                }
            }
        }

        // Tách chủ thể (cần mạng lần đầu); lỗi thì bỏ qua và vẽ như bình thường.
        var noEdge: BooleanArray = paperPx
        if (subject > 0) {
            val sm = SubjectMask.gridMask(src, gw, gh, fit, darkPaper)
            if (sm != null) {
                noEdge = SubjectMask.apply(sm, r, g, b, gw, gh, subject, darkPaper, paperPx)
                            }
                    }

        // Tìm viền đen có sẵn TRƯỚC khi làm rõ (làm rõ sẽ làm viền nhạt đi).
        val wantLines = smartLevel >= ImageAnalyzer.ENHANCE_OUTLINE && !darkPaper && pixelGrid <= 0 &&
            maxOf(gw, gh) <= 400
        val art = if (wantLines) {
            LineArt.find(FloatArray(n) { 0.299f * r[it] + 0.587f * g[it] + 0.114f * b[it] }, gw, gh, noEdge)
        } else null
        // Màu viền = màu trung bình của các nét trong ảnh gốc.
        var inkRgb = ImageAnalyzer.OUTLINE_RGB
        if (art != null) {
            var sr = 0.0
            var sg = 0.0
            var sb = 0.0
            var c = 0
            for (i in 0 until n) if (art.skeleton[i]) { sr += r[i]; sg += g[i]; sb += b[i]; c++ }
            if (c > 0) inkRgb = Color.rgb(
                (sr / c).toInt().coerceIn(0, 255), (sg / c).toInt().coerceIn(0, 255), (sb / c).toInt().coerceIn(0, 255)
            )
        }

        if (smartLevel >= ImageAnalyzer.ENHANCE) {
            ImageAnalyzer.enhance(r, g, b, gw, gh, paperPx)
        }

        if (hq) {
                        ImageFilters.sharpen(r, g, b, gw, gh, 0.45f)
                                    for (i in 0 until n) {
                lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            }
        }
                
        for (i in 0 until n) {
            lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
                    }
        val edge: BooleanArray? =
            if (art == null && wantLines)
                ImageAnalyzer.edgeMask(lum, gw, gh, noEdge)
            else null

        // Mép giữa ảnh và phần đệm trống của khung không phải nét viền của tranh.
        if (edge != null && fit == FIT_WHOLE) {
            val k = minOf(gw.toFloat() / src.width, gh.toFloat() / src.height)
            val left = (gw - src.width * k) / 2f
            val top = (gh - src.height * k) / 2f
                        for (i in 0 until n) {
                val x = i % gw
                val y = i / gw
                val nearSide = left >= 1f && (x < left + 3f || x > gw - left - 4f)
                val nearEnd = top >= 1f && (y < top + 3f || y > gh - top - 4f)
                if (nearSide || nearEnd) edge[i] = false
            }
        }

        val f0: FloatArray
        val f1: FloatArray
        val f2: FloatArray

        if (hq) {
            f0 = FloatArray(n)
            f1 = FloatArray(n)
            f2 = FloatArray(n)
            ImageFilters.toLab(r, g, b, f0, f1, f2)
        } else {
            f0 = r
            f1 = g
            f2 = b
        }

        val stepS = maxOf(1, n / 60_000)
        var sample = (0 until n step stepS)
            .filter { !paperPx[it] }
            .sortedBy { lum[it] }

        if (sample.isEmpty()) sample = listOf(0)

        val sn = sample.size
        val c0 = FloatArray(k)
        val c1 = FloatArray(k)
        val c2 = FloatArray(k)

        if (hq) {
            val first = sample[sn / 2]
            c0[0] = f0[first]
            c1[0] = f1[first]
            c2[0] = f2[first]

            val md = FloatArray(sn)

            for (j in 0 until sn) {
                val i = sample[j]
                val d0 = f0[i] - c0[0]
                val d1 = f1[i] - c1[0]
                val d2 = f2[i] - c2[0]
                md[j] = d0 * d0 + d1 * d1 + d2 * d2
            }

            for (c in 1 until k) {
                var bj = 0
                for (j in 1 until sn) {
                    if (md[j] > md[bj]) bj = j
                }

                val i = sample[bj]
                c0[c] = f0[i]
                c1[c] = f1[i]
                c2[c] = f2[i]

                for (j in 0 until sn) {
                    val q = sample[j]
                    val d0 = f0[q] - c0[c]
                    val d1 = f1[q] - c1[c]
                    val d2 = f2[q] - c2[c]
                    val dd = d0 * d0 + d1 * d1 + d2 * d2
                    if (dd < md[j]) md[j] = dd
                }
            }
        } else {
            for (c in 0 until k) {
                val idx = sample[(((c + 0.5f) / k) * sn).toInt().coerceIn(0, sn - 1)]
                c0[c] = f0[idx]
                c1[c] = f1[idx]
                c2[c] = f2[idx]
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

                if (dd < bd) {
                    bd = dd
                    best = c
                }
            }

            label[i] = best
        }

        for (iter in 0 until 30) {
            for (i in sample) assignOne(i)

            val s0 = FloatArray(k)
            val s1 = FloatArray(k)
            val s2 = FloatArray(k)
            val cnt = IntArray(k)

            for (i in sample) {
                val c = label[i]
                s0[c] += f0[i]
                s1[c] += f1[i]
                s2[c] += f2[i]
                cnt[c]++
            }

            var moved = 0f

            for (c in 0 until k) {
                if (cnt[c] > 0) {
                    val n0 = s0[c] / cnt[c]
                    val n1 = s1[c] / cnt[c]
                    val n2 = s2[c] / cnt[c]

                    moved += abs(n0 - c0[c]) +
                        abs(n1 - c1[c]) +
                        abs(n2 - c2[c])

                    c0[c] = n0
                    c1[c] = n1
                    c2[c] = n2
                }
            }

            if (moved < 0.05f * k) break
        }

        // Gán màu cho toàn ảnh: các điểm cùng ô Lab 1x1x1 dùng chung kết quả nên nhanh hơn rất nhiều.
        val labelCache = HashMap<Int, Int>()
        for (i in 0 until n) {
            if (paperPx[i]) {
                label[i] = k
                continue
            }
            val q0 = (f0[i] + 256f).toInt() and 0x3FF
            val q1 = (f1[i] + 256f).toInt() and 0x3FF
            val q2 = (f2[i] + 256f).toInt() and 0x3FF
            val key = (q0 shl 20) or (q1 shl 10) or q2
            val hit = labelCache[key]
            if (hit != null) {
                label[i] = hit
            } else {
                assignOne(i)
                labelCache[key] = label[i]
            }
        }

        // Gộp các màu gần nhau để nền chuyển sắc không bị chia dải, vùng tô đều và sạch hơn.
        if (mergeColors) PaletteTools.mergeClose(label, k, c0, c1, c2, MERGE_LAB_DIST)

        val cr = FloatArray(k)
        val cg = FloatArray(k)
        val cb = FloatArray(k)

        run {
            val cnt = IntArray(k)

            for (i in 0 until n) {
                val c = label[i]
                if (c == k) continue
                cr[c] += r[i]
                cg[c] += g[i]
                cb[c] += b[i]
                cnt[c]++
            }

            for (c in 0 until k) {
                if (cnt[c] > 0) {
                    val invCount = 1f / cnt[c].toFloat()
                    cr[c] *= invCount
                    cg[c] *= invCount
                    cb[c] *= invCount
                }
            }
        }

        ImageFilters.removeSpecks(
            label, gw, gh, k,
            maxOf(2, gw / 300),
            c0, c1, c2
        )

        val smooth = label
        if (art != null) LineArt.fillUnder(smooth, art.covered, gw, gh)
        val hsv = FloatArray(3)
        val count = IntArray(k + 1)

        for (i in 0 until n) count[smooth[i]]++

        class Cluster(
            val id: Int,
            val rgb: Int,
            val h: Float,
            val s: Float,
            val v: Float,
            val lum: Float,
            val paper: Boolean
        )

        val clusters = (0..k).filter { count[it] > 0 }.map { c ->
            if (c == k) {
                Cluster(k, PAPER_PURPLE, 285f, 0.016f, 0.99f, 250f, true)
            } else {
                val rgb = Color.rgb(
                    cr[c].roundToInt().coerceIn(0, 255),
                    cg[c].roundToInt().coerceIn(0, 255),
                    cb[c].roundToInt().coerceIn(0, 255)
                )

                Color.colorToHSV(rgb, hsv)

                val l = 0.299f * cr[c] + 0.587f * cg[c] + 0.114f * cb[c]

                Cluster(
                    c, rgb, hsv[0], hsv[1], hsv[2], l,
                    if (darkPaper) hsv[2] <= 0.12f
                    else usePaper && isPaperPurple(hsv[0], hsv[1], hsv[2])
                )
            }
        }

        if (pixelGrid <= 0) {
            val palette = IntArray(k + 1)
            for (cl in clusters) palette[cl.id] = cl.rgb
            Fringe.remove(smooth, gw, gh, palette)
        }
        // Màu nào không còn ô sau khi xoá màu pha thì bỏ hẳn, khỏi tốn thời gian chọn màu.
        val remaining = IntArray(k + 1)
        for (i in 0 until n) remaining[smooth[i]]++

        val drawn = clusters.filter { !it.paper && remaining[it.id] > 0 }.sortedByDescending { it.lum }
        val order = IntArray(k + 1) { -1 }

        for (j in drawn.indices) order[drawn[j].id] = j

        val layerSegs = Array(drawn.size) { ArrayList<Seg>() }

        for (y in 0 until gh) {
            val base = y * gw

            for (j in drawn.indices) {
                var x = 0

                while (x < gw) {
                    if (order[smooth[base + x]] == j) {
                        var e = x

                        while (e + 1 < gw && order[smooth[base + e + 1]] == j) e++

                        layerSegs[j].add(Seg(y, x, e))
                        x = e + 1
                    } else x++
                }
            }
        }

        val baseColors = drawn.mapIndexed { j, cl ->
            PlannedColor(cl.rgb, cl.h, cl.s, cl.v, layerSegs[j])
        }
        // Nét viền vẽ đè lên cuối cùng bằng màu đen để hình sắc nét.
        val edgeSegs = if (edge != null) ImageAnalyzer.edgeSegs(edge, gw, gh) else emptyList()
        // Viền được dò thành đường cong liền mạch thay vì các đoạn ngang rời rạc.
        val edgeLines = if (edge != null && edgeSegs.isNotEmpty()) LineTracer.trace(edge, gw, gh) else emptyList()
        val planned = if (art != null) {
            baseColors + ImageAnalyzer.outlineColor(
                ImageAnalyzer.edgeSegs(art.skeleton, gw, gh), art.lines, inkRgb
            )
        } else if (edgeSegs.isEmpty()) baseColors
        else baseColors + ImageAnalyzer.outlineColor(edgeSegs, edgeLines)

        val paperById = clusters.associate { it.id to it.paper }
        val rgbById = clusters.associate { it.id to it.rgb }
        val small = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        val paperCol = if (darkPaper) 0xFF010101.toInt() else 0xFFF2F2F2.toInt()
        val outPx = IntArray(n)

        for (i in 0 until n) {
            val id = smooth[i]
            outPx[i] = if (paperById[id] == true) paperCol
            else (rgbById[id] ?: Color.WHITE)
        }

        if (edge != null && edgeSegs.isNotEmpty()) {
            for (i in 0 until n) if (edge[i]) outPx[i] = ImageAnalyzer.OUTLINE_RGB
        }

        if (art != null) {
            for (i in 0 until n) if (art.skeleton[i]) outPx[i] = inkRgb
        }

        small.setPixels(outPx, 0, gw, 0, 0, gw, gh)

        val scale = (480 / gw).coerceAtLeast(1)
        val preview = Bitmap.createScaledBitmap(
            small,
            gw * scale,
            gh * scale,
            false
        )

        return Plan(gw, gh, planned, preview)
    }

    // Ước lượng bộ nhớ tạm trên mỗi ô lưới; dùng Long để tránh tràn số.
    private const val MAX_BYTES_PER_CELL = 256L

    /** Ngân sách MAX là giới hạn trên, không phải lời hứa cấp phát cố định. */
    private fun effectiveRamBudgetMb(requestedMb: Int): Int {
        val runtime = Runtime.getRuntime()
        val maxHeap = runtime.maxMemory().coerceAtLeast(1L)
        val usedHeap = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        val currentlyAvailable = (maxHeap - usedHeap).coerceAtLeast(8L * 1024L * 1024L)
        // Chỉ dùng tối đa 65% heap còn trống, chừa chỗ cho bitmap và UI.
        val safeBytes = (currentlyAvailable * 0.65).toLong()
        val requestedBytes = requestedMb.coerceAtLeast(16).toLong() * 1024L * 1024L
        return (minOf(requestedBytes, safeBytes) / (1024L * 1024L))
            .toInt().coerceAtLeast(8)
    }

    private fun maxColorsForBudget(budgetMb: Int): Int = when {
        budgetMb >= 1024 -> MAX_COLORS
        budgetMb >= 512 -> 112
        budgetMb >= 256 -> 96
        budgetMb >= 128 -> 72
        else -> 48
    }

    const val NORMAL_MAX_ROWS = 1200
    const val MAX_ROWS = 1800
    const val ULTRA_MAX_ROWS = 2500
    const val MAX_RAM_FOR_ULTRA_ROWS_MB = 200 * 1024

    /**
     * Máy có ngân sách RAM MAX lớn hơn 200 GB mới được bỏ giới hạn 1800 lên 2500 hàng.
     * Vẫn giữ giới hạn theo chiều cao canvas để không tạo nét nhỏ hơn khả năng hiển thị.
     */
    fun effectiveRows(
        progressive: Int,
        canvasHeightPx: Float,
        maxQuality: Boolean = false,
        maxRamMb: Int = 64,
        ultraRows: Boolean = maxQuality && maxRamMb > MAX_RAM_FOR_ULTRA_ROWS_MB,
        canvasAspect: Float = 0f
    ): Int {
        if (progressive <= 0) return 0
        val rowLimit = when {
            !maxQuality -> NORMAL_MAX_ROWS
            ultraRows -> ULTRA_MAX_ROWS
            else -> MAX_ROWS
        }
        val canvasLimit = canvasHeightPx.toInt().coerceAtLeast(8)
        return minOf(progressive, rowLimit, canvasLimit).coerceAtLeast(8)
    }

    fun isDarkBackground(src: Bitmap): Boolean =
        ImageFilters.hasDarkBorder(src)
}

