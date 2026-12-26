package com.autodraw.app.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.REF_W
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Một tab bộ phận của HiPaint. [inside] cho biết điểm (x, y) (0..1 theo khung canvas) có thuộc bộ phận đó không. */
class BodyPart(val name: String, val inside: (Float, Float) -> Boolean)

/**
 * Ba màn hình "nhân vật" của HiPaint (xem video mẫu). Vùng từng bộ phận lấy theo khung xương mẫu cố định
 * trong canvas (tư thế chữ A), nên ảnh 2D được căn vào [box] rồi cắt theo vùng của từng tab.
 */
enum class BodyKind(val label: String, val box: RectF, val parts: List<BodyPart>) {
    /** Tab: Ngực → Tay trái trên → Cẳng tay trái → Tay phải trên → Cẳng tay phải → Lưng. */
    SHIRT(
        "Áo", RectF(0.19f, 0.29f, 0.81f, 0.70f),
        listOf(
            BodyPart("Ngực", rect(0.38f, 0.28f, 0.62f, 0.58f)),
            BodyPart("Tay trái trên", cap(0.425f, 0.42f, 0.062f, 0.235f, 0.655f, 0.068f, 0f, 0.52f)),
            BodyPart("Cẳng tay trái", cap(0.425f, 0.42f, 0.062f, 0.235f, 0.655f, 0.068f, 0.48f, 1f)),
            BodyPart("Tay phải trên", cap(0.575f, 0.42f, 0.062f, 0.765f, 0.655f, 0.068f, 0f, 0.52f)),
            BodyPart("Cẳng tay phải", cap(0.575f, 0.42f, 0.062f, 0.765f, 0.655f, 0.068f, 0.48f, 1f)),
            BodyPart("Lưng", rect(0.38f, 0.28f, 0.62f, 0.58f))
        )
    ),

    /** Tab: Eo → Chân trái trên → Chân trái dưới → Chân phải trên → Chân phải dưới. */
    PANTS(
        "Quần", RectF(0.26f, 0.14f, 0.74f, 0.88f),
        listOf(
            BodyPart("Eo", rect(0.40f, 0.14f, 0.70f, 0.42f)),
            BodyPart("Chân trái trên", cap(0.46f, 0.36f, 0.065f, 0.345f, 0.83f, 0.075f, 0f, 0.45f)),
            BodyPart("Chân trái dưới", cap(0.46f, 0.36f, 0.065f, 0.345f, 0.83f, 0.075f, 0.40f, 1f)),
            BodyPart("Chân phải trên", cap(0.60f, 0.36f, 0.060f, 0.645f, 0.82f, 0.075f, 0f, 0.45f)),
            BodyPart("Chân phải dưới", cap(0.60f, 0.36f, 0.060f, 0.645f, 0.82f, 0.075f, 0.40f, 1f))
        )
    ),

    /** Màn hình đầu: một tab "Tóc mái" phủ cả đầu. Nếu còn tab khác, thêm BodyPart vào đây. */
    HEAD(
        "Đầu", RectF(0.14f, 0.14f, 0.86f, 0.86f),
        listOf(BodyPart("Tóc mái") { _, _ -> true })
    );
}

/** Chừa thêm một chút quanh vùng để nét viền của bộ phận không bị cắt cụt. */
private const val BODY_MARGIN = 0.012f

private fun rect(l: Float, t: Float, r: Float, b: Float): (Float, Float) -> Boolean =
    { x, y -> x >= l - BODY_MARGIN && x <= r + BODY_MARGIN && y >= t - BODY_MARGIN && y <= b + BODY_MARGIN }

/** Đoạn viên nang thon từ (ax, ay, bán kính ar) tới (bx, by, br), chỉ lấy tham số t trong [t0, t1]. */
private fun cap(
    ax: Float, ay: Float, ar: Float, bx: Float, by: Float, br: Float, t0: Float, t1: Float
): (Float, Float) -> Boolean = { x, y ->
    val dx = bx - ax
    val dy = by - ay
    val t = (((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)).coerceIn(t0, t1)
    val r = ar + (br - ar) * t
    hypot(x - (ax + dx * t), y - (ay + dy * t)) <= r + BODY_MARGIN
}

/**
 * Vẽ ảnh 2D lên các tab bộ phận của HiPaint: phân tích ảnh (tìm phần nội dung, bỏ nền), căn vào khung xương mẫu,
 * gom màu một lần, rồi với MỖI tab chỉ giữ các ô nằm trong vùng bộ phận đó và vẽ dần. Giữa hai tab, app bấm sang tab kế.
 *
 * Mỗi tab chỉ được dựng bước vẽ khi tới lượt (qua [Step.Load]) để nhẹ bộ nhớ.
 */
object BodyPlanner {

    class Session(
        /** Ảnh của bộ phận thứ i; null = không có ảnh, bỏ qua. */
        private val image: (Int) -> Bitmap?,
        has: (Int) -> Boolean,
        private val cal: Calibration,
        private val w: Int,
        private val h: Int,
        private val canvas: RectF,
        val kind: BodyKind,
        private val auto: Boolean,
        private val brushMax: Int,
        private val detail: Int,
        private val gridRows: Int,
        private val maxQuality: Boolean,
        private val maxRamMb: Int = 512,
        private val ultraRowsAllowed: Boolean = false,
        private val mergeColors: Boolean = true
    ) {
        /** Các tab có ảnh. */
        val filled: List<Int> = kind.parts.indices.filter(has)
        /** Chỉ đi tới tab cuối cùng có ảnh. */
        val count: Int = (filled.lastOrNull() ?: -1) + 1
        private val state = FloatArray(4) // H, S, V đang đặt trong HiPaint và số thứ tự loại bút, nối tiếp giữa các tab

        private fun planFor(i: Int): ImagePlanner.Plan? {
            val bmp = image(i) ?: return null
            val aspect = canvas.width() / canvas.height()
            val (composed, dark) = compose(bmp, bounds(kind.parts[i], kind.box), aspect)
            val plan = ImagePlanner.plan(
                composed, aspect, detail, gridRows, ImagePlanner.FIT_WHOLE, dark,
                maxQuality, maxRamMb, ultraRows = ultraRowsAllowed, mergeColors = mergeColors
            )
            composed.recycle()
            return plan
        }

        /** Bước vẽ của tab [i]. Phải gọi lần lượt i = 0, 1, 2… vì màu H/S/V nối tiếp từ tab trước. */
        fun stepsFor(i: Int): Pair<ImagePlanner.Plan?, List<Step>> {
            val plan = planFor(i)
            val clipped = plan?.let { clip(it, kind.parts[i]) }
            val steps = ArrayList<Step>()
            if (i > 0) steps.addAll(nextTabSteps(i))
            steps.add(Step.Part(i))
            if (clipped != null) steps.addAll(DrawPlan.toSteps(clipped, cal, w, h, canvas, auto, brushMax, state))
            if (i + 1 < count) steps.add(Step.Load(i + 1))
            return (clipped ?: plan) to steps
        }

        /** Bấm sang tab kế: app tự tìm ô xanh đang chọn trong ảnh chụp rồi bấm ngay bên phải nó. */
        private fun nextTabSteps(index: Int): List<Step> {
            val p = cal.point(Target.PART_TAB)
            val fallbackX = min(p.x * w + (190f * w / REF_W) * index, w * 0.9f)
            return listOf(Step.Wait(500), Step.NextTab(p.y * h, fallbackX), Step.Wait(900))
        }
    }

    /** Khung bao vùng của bộ phận (dò theo lưới 200×200), giới hạn trong [limit]. */
    private fun bounds(part: BodyPart, limit: RectF): RectF {
        val r = RectF(1f, 1f, 0f, 0f)
        for (yi in 0..200) for (xi in 0..200) {
            val x = xi / 200f
            val y = yi / 200f
            if (part.inside(x, y)) {
                r.left = min(r.left, x); r.top = min(r.top, y)
                r.right = max(r.right, x); r.bottom = max(r.bottom, y)
            }
        }
        // Đầu phủ cả canvas nên dùng khung mẫu.
        return if (r.width() > 0.99f) limit else r
    }

    /** Giữ lại các ô của [plan] nằm trong vùng của [part]; null nếu bộ phận đó không có gì để vẽ. */
    private fun clip(plan: ImagePlanner.Plan, part: BodyPart): ImagePlanner.Plan? {
        val colors = ArrayList<ImagePlanner.PlannedColor>()
        for (c in plan.colors) {
            val segs = ArrayList<ImagePlanner.Seg>()
            for (s in c.segs) {
                val fy = (s.row + 0.5f) / plan.gridH
                var x = s.x0
                while (x <= s.x1) {
                    if (part.inside((x + 0.5f) / plan.gridW, fy)) {
                        val start = x
                        while (x + 1 <= s.x1 && part.inside((x + 1.5f) / plan.gridW, fy)) x++
                        segs.add(ImagePlanner.Seg(s.row, start, x))
                    }
                    x++
                }
            }
            if (segs.isNotEmpty()) colors.add(ImagePlanner.PlannedColor(c.rgb, c.h, c.s, c.v, segs))
        }
        return if (colors.isEmpty()) null else ImagePlanner.Plan(plan.gridW, plan.gridH, colors, plan.preview)
    }

    /**
     * Phân tích ảnh: tìm khung bao của phần nội dung (khác màu nền / không trong suốt), rồi đặt phần đó vào [box]
     * (giữ tỉ lệ, canh giữa) trên một ảnh cùng tỉ lệ canvas. Trả về ảnh đã căn và cờ "nền tối".
     */
    private fun compose(src: Bitmap, box: RectF, aspect: Float): Pair<Bitmap, Boolean> {
        val crop = contentBounds(src)
        // Nền bỏ đi (không vẽ) là màu tím rất nhạt; ảnh nền đen thì nền đen. Màu trắng của ảnh vẫn được vẽ.
        val dark = ImagePlanner.isDarkBackground(src)
        val bg = if (dark) Color.BLACK else ImagePlanner.PAPER_PURPLE
        val outW = 1024
        val outH = (outW / aspect).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(bg)
        val dst = RectF(box.left * outW, box.top * outH, box.right * outW, box.bottom * outH)
        val s = min(dst.width() / crop.width(), dst.height() / crop.height())
        val dw = crop.width() * s
        val dh = crop.height() * s
        val cx = dst.centerX()
        val cy = dst.centerY()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        cv.drawBitmap(src, crop, RectF(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f), paint)
        return out to dark
    }

    /** Màu nền: trắng nếu ảnh có nền trong suốt, ngược lại là màu trung bình của các điểm ở viền ảnh. */
    private fun backgroundColor(src: Bitmap): Int {
        val small = thumb(src)
        var hasAlpha = false
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0
        fun add(x: Int, y: Int) {
            val c = small.getPixel(x, y)
            if (Color.alpha(c) < 200) hasAlpha = true
            r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
        }
        for (x in 0 until small.width) { add(x, 0); add(x, small.height - 1) }
        for (y in 0 until small.height) { add(0, y); add(small.width - 1, y) }
        small.recycle()
        return if (hasAlpha || n == 0) Color.WHITE else Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** Hình chữ nhật (toạ độ ảnh gốc) bao quanh phần nội dung, thêm 2% lề; cả ảnh nếu không tìm được nội dung. */
    private fun contentBounds(src: Bitmap): Rect {
        val small = thumb(src)
        val bg = backgroundColor(src)
        val sw = small.width
        val sh = small.height
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        small.recycle()
        var minX = sw; var minY = sh; var maxX = -1; var maxY = -1
        var count = 0
        for (y in 0 until sh) for (x in 0 until sw) {
            val c = px[y * sw + x]
            val content = if (Color.alpha(c) < 200) {
                Color.alpha(c) > 40
            } else {
                abs(Color.red(c) - Color.red(bg)) + abs(Color.green(c) - Color.green(bg)) +
                    abs(Color.blue(c) - Color.blue(bg)) > 48
            }
            if (content) {
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (count < sw * sh / 500 || maxX < minX || maxY < minY) return Rect(0, 0, src.width, src.height)
        val kx = src.width.toFloat() / sw
        val ky = src.height.toFloat() / sh
        val padX = (src.width * 0.02f).toInt()
        val padY = (src.height * 0.02f).toInt()
        return Rect(
            max(0, (minX * kx).toInt() - padX),
            max(0, (minY * ky).toInt() - padY),
            min(src.width, ((maxX + 1) * kx).toInt() + padX),
            min(src.height, ((maxY + 1) * ky).toInt() + padY)
        )
    }

    /** Bản thu nhỏ (cạnh dài ≤ 200 px) để phân tích nhanh. */
    private fun thumb(src: Bitmap): Bitmap {
        val k = 200f / max(src.width, src.height)
        if (k >= 1f) return src.copy(Bitmap.Config.ARGB_8888, false)
        return Bitmap.createScaledBitmap(
            src, (src.width * k).toInt().coerceAtLeast(1), (src.height * k).toInt().coerceAtLeast(1), true
        )
    }
}
