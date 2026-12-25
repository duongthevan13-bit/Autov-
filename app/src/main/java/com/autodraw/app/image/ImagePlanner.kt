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
        subject: Int = SubjectMask.mode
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
        val k = if (pixelGrid > 0) 16 else if (maxQuality) maxColorsForBudget(maxBudgetMb) else COLOR_COUNT[d]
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
        val wantLines = smartLevel >= ImageAnalyzer.ENHANCE_OUTLINE && !darkPaper && pixelGrid <= 0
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
