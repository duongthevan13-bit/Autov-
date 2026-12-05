package com.autodraw.app.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.autodraw.app.config.Screen
import com.autodraw.app.image.ImagePlanner

/**
 * Khung xem trước tranh: nền tối, phần CHƯA vẽ hiện mờ, phần ĐÃ vẽ xong được tô màu thật.
 * Chạm vào để chuyển qua lại giữa "tiến độ" và "tranh hoàn chỉnh".
 */
class PreviewView(context: Context, private val plan: ImagePlanner.Plan) : View(context) {

    private val gw = plan.gridW
    private val gh = plan.gridH
    private val drawn = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
    private val total = plan.colors.sumOf { c -> c.segs.sumOf { it.x1 - it.x0 + 1 } }.coerceAtLeast(1)
    private var done = 0 // số ô đã được tô
    private var showFinal = false
    private val dp = resources.displayMetrics.density

    private val basePaint = Paint().apply { color = 0xFF37393D.toInt() }
    private val dimPaint = Paint().apply { alpha = 70 }
    private val plain = Paint()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12 * dp
        color = Color.WHITE
        setShadowLayer(3f, 0f, 0f, Color.BLACK)
    }
    private val dst = RectF()

    init {
        setOnClickListener {
            showFinal = !showFinal
            invalidate()
        }
    }

    /** Tô xong một nét (từ hàng seg.row, phủ [rows] hàng, ô x0..x1) bằng màu [rgb]. */
    fun mark(seg: ImagePlanner.Seg, rgb: Int, rows: Int = 1) {
        val argb = rgb or 0xFF000000.toInt()
        for (y in seg.row.coerceAtLeast(0) until (seg.row + rows).coerceAtMost(gh)) {
            for (x in seg.x0.coerceAtLeast(0)..seg.x1.coerceAtMost(gw - 1)) {
                if (drawn.getPixel(x, y) == 0) done++
                drawn.setPixel(x, y, argb)
            }
        }
        postInvalidateOnAnimation() // gộp nhiều nét thành một lần vẽ lại mỗi khung hình
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec).takeIf { it > 0 } ?: (200 * dp).toInt()
        setMeasuredDimension(w, (w.toFloat() * gh / gw).toInt().coerceAtLeast(1))
    }

    override fun onDraw(c: Canvas) {
        dst.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRect(dst, basePaint)
        if (showFinal) {
            c.drawBitmap(plan.preview, null, dst, plain)
        } else {
            c.drawBitmap(plan.preview, null, dst, dimPaint)
            c.drawBitmap(drawn, null, dst, plain)
        }
        val label = if (showFinal) "Tranh hoàn chỉnh" else "Đã vẽ ${(done * 100L / total).coerceAtMost(100)}%"
        c.drawText(label, 6 * dp, height - 6 * dp, textPaint)
    }
}

/** Cửa sổ nổi chứa [PreviewView]: kéo bằng thanh tiêu đề, đổi cỡ (⤢), đổi độ mờ (◐), đóng (✕). */
class PreviewWindow(
    private val ctx: Context,
    private val wm: WindowManager,
    private val onClosed: () -> Unit
) {
    private val dp = ctx.resources.displayMetrics.density
    private val screenW = Screen.realSize(ctx).first

    private var root: LinearLayout? = null
    private var box: LinearLayout? = null
    private var lp: WindowManager.LayoutParams? = null
    private var view: PreviewView? = null
    private var sizeIdx = 0
    private var alphaIdx = 0
    private var passThrough = false

    val isShowing: Boolean get() = root != null

    fun show(plan: ImagePlanner.Plan) {
        if (root != null) {
            setPlan(plan)
            return
        }
        val r = build()
        val params = WindowManager.LayoutParams(
            widthPx(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - widthPx() - 8 * dp).toInt().coerceAtLeast(0)
            y = (72 * dp).toInt()
        }
        wm.addView(r, params)
        root = r
        lp = params
        setPlan(plan)
    }

    /** Đổi sang kế hoạch mới (xoá phần đã tô). */
    fun setPlan(plan: ImagePlanner.Plan) {
        val b = box ?: return
        view?.let { b.removeView(it) }
        val v = PreviewView(ctx, plan)
        b.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        view = v
    }

    fun mark(seg: ImagePlanner.Seg, rgb: Int, rows: Int = 1) {
        view?.mark(seg, rgb, rows)
    }

    /** Khi đang vẽ: cho cử chỉ chạm xuyên qua cửa sổ này để không chặn nét vẽ. */
    fun setPassThrough(on: Boolean) {
        passThrough = on
        val r = root ?: return
        val p = lp ?: return
        p.flags = flags()
        try { wm.updateViewLayout(r, p) } catch (_: IllegalArgumentException) { }
    }

    fun hide() {
        root?.let {
            try { wm.removeView(it) } catch (_: IllegalArgumentException) { }
        }
        root = null
        box = null
        lp = null
        view = null
    }

    private fun flags(): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (passThrough) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return f
    }

    private fun widthPx() = (screenW * SIZES[sizeIdx]).toInt()

    private fun build(): LinearLayout {
        val title = TextView(ctx).apply {
            text = "⠿ Xem"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
            setOnTouchListener(object : View.OnTouchListener {
                var lastX = 0f
                var lastY = 0f
                override fun onTouch(v: View, e: MotionEvent): Boolean {
                    val p = lp ?: return false
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { lastX = e.rawX; lastY = e.rawY }
                        MotionEvent.ACTION_MOVE -> {
                            p.x += (e.rawX - lastX).toInt()
                            p.y += (e.rawY - lastY).toInt()
                            lastX = e.rawX; lastY = e.rawY
                            root?.let { wm.updateViewLayout(it, p) }
                        }
                    }
                    return true
                }
            })
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(smallBtn("⤢") { cycleSize() })
            addView(smallBtn("◐") { cycleAlpha() })
            addView(smallBtn("✕") { hide(); onClosed() })
        }
        val b = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box = b
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xE6212121.toInt())
                cornerRadius = 10 * dp
            }
            setPadding((4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            addView(header)
            addView(b)
        }
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        setOnClickListener { onClick() }
    }

    private fun cycleSize() {
        sizeIdx = (sizeIdx + 1) % SIZES.size
        val r = root ?: return
        val p = lp ?: return
        p.width = widthPx()
        p.x = p.x.coerceIn(0, (screenW - p.width).coerceAtLeast(0))
        try { wm.updateViewLayout(r, p) } catch (_: IllegalArgumentException) { }
    }

    private fun cycleAlpha() {
        alphaIdx = (alphaIdx + 1) % ALPHAS.size
        root?.alpha = ALPHAS[alphaIdx]
    }

    private companion object {
        val SIZES = floatArrayOf(0.38f, 0.58f, 0.90f)
        val ALPHAS = floatArrayOf(1f, 0.6f, 0.3f)
    }
}

/**
 * "Bóng" ảnh phủ mờ đúng lên khung canvas (không chạm được, chạm xuyên qua) để thấy trước ảnh sẽ nằm ở đâu
 * trong app vẽ, trước khi bấm vẽ. Phần giấy trắng được làm trong suốt.
 */
class GhostOverlay(private val ctx: Context, private val wm: WindowManager) {

    private var img: ImageView? = null
    val isShowing: Boolean get() = img != null

    fun show(plan: ImagePlanner.Plan, canvasPx: RectF) {
        hide()
        val ghost = plan.preview.copy(Bitmap.Config.ARGB_8888, true) ?: return
        val w = ghost.width
        val h = ghost.height
        val px = IntArray(w * h)
        ghost.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) if (px[i] == PAPER || px[i] == PAPER_DARK) px[i] = Color.TRANSPARENT
        ghost.setPixels(px, 0, w, 0, 0, w, h)

        val v = ImageView(ctx).apply {
            setImageBitmap(ghost)
            scaleType = ImageView.ScaleType.FIT_XY
            alpha = 0.4f
        }
        val lp = WindowManager.LayoutParams(
            canvasPx.width().toInt().coerceAtLeast(1),
            canvasPx.height().toInt().coerceAtLeast(1),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = canvasPx.left.toInt()
            y = canvasPx.top.toInt()
        }
        wm.addView(v, lp)
        img = v
    }

    fun hide() {
        img?.let {
            try { wm.removeView(it) } catch (_: IllegalArgumentException) { }
        }
        img = null
    }

    private companion object {
        /** Màu giấy dùng trong ImagePlanner.plan khi dựng ảnh xem trước. */
        val PAPER = 0xFFF2F2F2.toInt()
        val PAPER_DARK = 0xFF010101.toInt()
    }
}
