package com.autodraw.app.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Group
import com.autodraw.app.config.Target
import kotlin.math.hypot

/**
 * Lớp phủ toàn màn hình để căn: (FRAME) khung vùng canvas, hoặc (POINTS) các dấu + trên từng nút của app vẽ đích.
 * Mọi toạ độ bên trong là pixel màn hình; lưu xuống [Calibration] dưới dạng tỉ lệ.
 */
class EditView(
    context: Context,
    private val cal: Calibration,
    private val screenW: Int,
    private val screenH: Int
) : View(context) {

    enum class Mode { FRAME, POINTS }

    var mode: Mode = Mode.FRAME
        private set
    var group: Group = Group.TOOLS
        private set

    private val dp = resources.displayMetrics.density
    private val rect = RectF()
    private val pts = LinkedHashMap<Target, PointF>()
    private val loc = IntArray(2)

    private val green = 0xFF00E676.toInt()
    private val orange = 0xFFFFA000.toInt()

    private val paintLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3 * dp; color = green
    }
    /** Nền khung: màu tím rất nhạt (~3%) để không che hình bóng. */
    private val paintFill = Paint().apply { style = Paint.Style.FILL; color = 0x089C27B0 }
    private val paintHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = green }
    private val paintMark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; color = orange
    }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12 * dp; color = 0xFFFFFFFF.toInt(); setShadowLayer(3f, 0f, 0f, 0xFF000000.toInt())
    }

    /** Bóng ảnh vẽ trong khung (kéo khung thế nào, hình nằm đúng thế ấy). */
    private var ghost: Bitmap? = null
    private var caption: String = ""
    private val paintGhost = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 150 }

    /** Gọi khi vừa thả tay sau khi kéo khung (đã tự lưu khung). */
    var onFrameReleased: (() -> Unit)? = null

    /** Khi chia nhiều phần: lưới cột × hàng và tỉ lệ ảnh để vẽ đường chia + số thứ tự trong khung. */
    private var gridCols = 1
    private var gridRows = 1
    private var imageAspect = 0f
    private val paintGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = 0xFFFFEB3B.toInt()
    }
    private val paintNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * dp; isFakeBoldText = true; color = 0xFFFFEB3B.toInt()
        setShadowLayer(3f, 0f, 0f, 0xFF000000.toInt())
    }

    fun setGhost(preview: Bitmap?, text: String = "", cols: Int = 1, rows: Int = 1, aspect: Float = 0f) {
        ghost = preview?.let { GhostImage.fromPreview(it) }
        caption = text
        gridCols = cols
        gridRows = rows
        imageAspect = aspect
        invalidate()
    }

    private var dragCorner = -1
    private var dragMove = false
    private var dragPt: PointF? = null
    private var lastX = 0f
    private var lastY = 0f

    init {
        reload()
    }

    fun switchTo(m: Mode, g: Group = Group.TOOLS) {
        mode = m
        group = g
        reload()
        invalidate()
    }

    /** Chỉ các điểm thuộc nhóm đang căn mới được hiện và kéo. */
    private fun visible(): Map<Target, PointF> = pts.filter { (t, _) -> group in t.groups }

    private fun reload() {
        val c = cal.canvas()
        rect.set(c.left * screenW, c.top * screenH, c.right * screenW, c.bottom * screenH)
        pts.clear()
        for (t in Target.values()) {
            val p = cal.point(t)
            pts[t] = PointF(p.x * screenW, p.y * screenH)
        }
    }

    /** Ghi cả khung và các điểm xuống bộ nhớ. */
    fun commit() {
        cal.setCanvas(RectF(rect.left / screenW, rect.top / screenH, rect.right / screenW, rect.bottom / screenH))
        for ((t, p) in pts) cal.setPoint(t, p.x / screenW, p.y / screenH)
    }

    private fun corners() = listOf(
        PointF(rect.left, rect.top), PointF(rect.right, rect.top),
        PointF(rect.right, rect.bottom), PointF(rect.left, rect.bottom)
    )

    override fun onDraw(c: Canvas) {
        getLocationOnScreen(loc)
        c.save()
        c.translate(-loc[0].toFloat(), -loc[1].toFloat())
        if (mode == Mode.FRAME) {
            c.drawRect(rect, paintFill)
            ghost?.let { c.drawBitmap(it, null, rect, paintGhost) }
            drawGrid(c)
            c.drawRect(rect, paintLine)
            for (p in corners()) c.drawCircle(p.x, p.y, 12 * dp, paintHandle)
            c.drawText("Kéo góc/khung cho khớp canvas: hình trong khung = đúng cách sẽ vẽ", 16 * dp, 96 * dp, paintText)
            if (caption.isNotEmpty()) c.drawText(caption, 16 * dp, 114 * dp, paintText)
        } else {
            for ((t, p) in visible()) {
                c.drawCircle(p.x, p.y, 10 * dp, paintMark)
                c.drawLine(p.x - 16 * dp, p.y, p.x + 16 * dp, p.y, paintMark)
                c.drawLine(p.x, p.y - 16 * dp, p.x, p.y + 16 * dp, paintMark)
                c.drawText(t.short, p.x + 12 * dp, p.y - 12 * dp, paintText)
            }
            c.drawText("${group.label}: kéo dấu + vào đúng vị trí", 16 * dp, 96 * dp, paintText)
            c.drawText(group.hint, 16 * dp, 114 * dp, paintText)
        }
        c.restore()
    }

    /** Đường chia phần và số 1…N trên ảnh nằm trong khung (cùng số được viết bằng bút ở góc mỗi phần). */
    private fun drawGrid(c: Canvas) {
        if (gridCols * gridRows <= 1 || imageAspect <= 0f) return
        val fa = rect.width() / rect.height()
        val iw: Float
        val ih: Float
        if (imageAspect > fa) { iw = rect.width(); ih = iw / imageAspect } else { ih = rect.height(); iw = ih * imageAspect }
        val l = rect.centerX() - iw / 2f
        val t = rect.centerY() - ih / 2f
        c.drawRect(l, t, l + iw, t + ih, paintGrid)
        for (i in 1 until gridCols) c.drawLine(l + iw * i / gridCols, t, l + iw * i / gridCols, t + ih, paintGrid)
        for (j in 1 until gridRows) c.drawLine(l, t + ih * j / gridRows, l + iw, t + ih * j / gridRows, paintGrid)
        for (r in 0 until gridRows) for (k in 0 until gridCols) {
            c.drawText((r * gridCols + k + 1).toString(), l + iw * k / gridCols + 4 * dp, t + ih * r / gridRows + 16 * dp, paintNum)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.rawX
        val y = e.rawY
        val grab = 48 * dp
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = x; lastY = y
                if (mode == Mode.FRAME) {
                    dragCorner = corners().indexOfFirst { hypot(it.x - x, it.y - y) < grab }
                    dragMove = dragCorner < 0 && rect.contains(x, y)
                } else {
                    val nearest = visible().values.minByOrNull { hypot(it.x - x, it.y - y) }
                    dragPt = nearest?.takeIf { hypot(it.x - x, it.y - y) < grab }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX
                val dy = y - lastY
                lastX = x; lastY = y
                if (mode == Mode.FRAME) {
                    when {
                        dragCorner >= 0 -> {
                            when (dragCorner) {
                                0 -> { rect.left = x; rect.top = y }
                                1 -> { rect.right = x; rect.top = y }
                                2 -> { rect.right = x; rect.bottom = y }
                                3 -> { rect.left = x; rect.bottom = y }
                            }
                            clampRect()
                        }
                        dragMove -> {
                            rect.offset(dx, dy)
                            if (rect.left < 0) rect.offset(-rect.left, 0f)
                            if (rect.top < 0) rect.offset(0f, -rect.top)
                            if (rect.right > screenW) rect.offset(screenW - rect.right, 0f)
                            if (rect.bottom > screenH) rect.offset(0f, screenH - rect.bottom)
                        }
                    }
                } else {
                    dragPt?.let {
                        it.x = (it.x + dx).coerceIn(0f, screenW.toFloat())
                        it.y = (it.y + dy).coerceIn(0f, screenH.toFloat())
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val draggedFrame = mode == Mode.FRAME && (dragCorner >= 0 || dragMove)
                dragCorner = -1; dragMove = false; dragPt = null
                if (draggedFrame) {
                    commit() // kéo xong là khoá luôn: cách vẽ cố định theo khung này
                    onFrameReleased?.invoke()
                }
            }
        }
        return true
    }

    private fun clampRect() {
        val min = 80 * dp
        rect.left = rect.left.coerceIn(0f, rect.right - min)
        rect.right = rect.right.coerceIn(rect.left + min, screenW.toFloat())
        rect.top = rect.top.coerceIn(0f, rect.bottom - min)
        rect.bottom = rect.bottom.coerceIn(rect.top + min, screenH.toFloat())
    }
}
