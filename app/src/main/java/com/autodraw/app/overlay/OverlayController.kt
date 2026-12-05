package com.autodraw.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Group
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.service.DrawPlan
import com.autodraw.app.service.AutoDrawService
import com.autodraw.app.service.GestureRunner
import com.autodraw.app.service.TestPlans

/**
 * Quản lý bảng điều khiển nổi và lớp phủ căn chỉnh, gắn trực tiếp vào AccessibilityService
 * (TYPE_ACCESSIBILITY_OVERLAY nên không cần quyền "Hiển thị trên ứng dụng khác").
 */
class OverlayController(
    private val service: AutoDrawService,
    private val runner: GestureRunner
) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val cal = Calibration(service)
    private val dp = service.resources.displayMetrics.density

    private var panel: View? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var edit: EditView? = null
    private var editMode: EditView.Mode? = null
    private var editGroup: Group? = null

    private lateinit var headerView: TextView
    private lateinit var pauseBtn: Button
    private lateinit var frameBtn: Button
    private lateinit var groupBtns: Map<Group, Button>

    // ---------- hiển thị / ẩn ----------

    fun show() {
        if (panel != null) return
        val v = buildPanel()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpi(8)
            y = (screenSize().second * 0.62f).toInt()
        }
        wm.addView(v, lp)
        panel = v
        panelLp = lp
        runner.onStateChanged = { refreshState() }
        refreshState()
    }

    fun hide() {
        runner.onStateChanged = null
        runner.stop()
        stopEdit()
        panel?.let {
            try { wm.removeView(it) } catch (_: IllegalArgumentException) { }
        }
        panel = null
        panelLp = null
    }

    // ---------- giao diện bảng điều khiển ----------

    private fun buildPanel(): View {
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xE6212121.toInt(), 14)
            setPadding(dpi(6), dpi(6), dpi(6), dpi(6))
        }

        headerView = TextView(service).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dpi(6), dpi(2), dpi(6), dpi(6))
            setOnTouchListener(object : View.OnTouchListener {
                var lastX = 0f
                var lastY = 0f
                override fun onTouch(v: View, e: MotionEvent): Boolean {
                    val lp = panelLp ?: return false
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { lastX = e.rawX; lastY = e.rawY }
                        MotionEvent.ACTION_MOVE -> {
                            lp.x += (e.rawX - lastX).toInt()
                            lp.y += (e.rawY - lastY).toInt()
                            lastX = e.rawX; lastY = e.rawY
                            panel?.let { wm.updateViewLayout(it, lp) }
                        }
                    }
                    return true
                }
            })
        }
        root.addView(headerView)

        pauseBtn = button("⏸ Tạm dừng") { togglePause() }
        frameBtn = button("Khung") { toggleEdit(EditView.Mode.FRAME) }
        groupBtns = Group.values().associateWith { g ->
            button(g.short) { toggleEdit(EditView.Mode.POINTS, g) }
        }

        val groupLabel = TextView(service).apply {
            text = "Căn nút:"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dpi(6), 0, dpi(4), 0)
        }

        root.addView(row(
            button("Vẽ thử") { runDrawTest() },
            button("Thử nút") { runButtonTest() },
            button("Thử lớp") { runLayerTest() }
        ))
        root.addView(row(button("🎨 Vẽ ảnh") { runImage() }, pauseBtn, button("⏹ Dừng") { runner.stop() }))
        root.addView(row(frameBtn, button("Ẩn") { hide() }))
        root.addView(row(groupLabel, *groupBtns.values.toTypedArray()))
        return root
    }

    private fun button(label: String, onClick: () -> Unit) = Button(service).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = rounded(0xFF37474F.toInt(), 8)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dpi(10), dpi(6), dpi(10), dpi(6))
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        for (v in views) {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dpi(2), dpi(2), dpi(2), dpi(2)) }
            addView(v, lp)
        }
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * dp
    }

    private fun refreshState() {
        if (panel == null) return
        val s = when (runner.state) {
            GestureRunner.State.IDLE -> "Sẵn sàng"
            GestureRunner.State.RUNNING -> "Đang chạy"
            GestureRunner.State.PAUSED -> "Tạm dừng"
        }
        headerView.text = "⠿ AutoDraw · $s"
        pauseBtn.text = if (runner.state == GestureRunner.State.PAUSED) "▶ Tiếp tục" else "⏸ Tạm dừng"
    }

    private fun refreshLabels() {
        if (panel == null) return
        frameBtn.text = if (editMode == EditView.Mode.FRAME) "Lưu khung" else "Khung"
        for ((g, b) in groupBtns) {
            b.text = if (editMode == EditView.Mode.POINTS && editGroup == g) "Lưu" else g.short
        }
    }

    // ---------- hành động ----------

    private fun togglePause() {
        when (runner.state) {
            GestureRunner.State.RUNNING -> runner.pause()
            GestureRunner.State.PAUSED -> runner.resume()
            GestureRunner.State.IDLE -> toast("Chưa có lệnh vẽ nào đang chạy")
        }
    }

    private fun runDrawTest() {
        stopEdit()
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        runner.start(TestPlans.drawTest(px))
    }

    private fun runButtonTest() {
        stopEdit()
        val (w, h) = screenSize()
        runner.start(TestPlans.buttonTest(cal, w, h))
    }

    /** Đọc ảnh đã chọn, xử lý ở luồng nền rồi phát nét vẽ thật. */
    private fun runImage() {
        stopEdit()
        val bmp = ImageStore.load(service)
        if (bmp == null) {
            toast("Chưa chọn ảnh: mở app AutoDraw, bấm \"3. Chọn ảnh\"")
            return
        }
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val detail = ImageStore.detail(service)
        toast("Đang xử lý ảnh…")
        Thread {
            val plan = ImagePlanner.plan(bmp, px.width() / px.height(), detail)
            val steps = DrawPlan.toSteps(plan, cal, w, h, px)
            val minutes = (DrawPlan.estimateMs(steps) / 60000.0).let { Math.round(it).coerceAtLeast(1L) }
            Handler(Looper.getMainLooper()).post {
                if (panel == null) return@post
                toast("${plan.strokeCount} nét, ${plan.colors.size} màu, khoảng $minutes phút")
                runner.start(steps)
            }
        }.start()
    }

    private fun runLayerTest() {
        stopEdit()
        val (w, h) = screenSize()
        runner.start(TestPlans.layerTest(cal, w, h))
    }

    // ---------- chế độ căn chỉnh ----------

    private fun toggleEdit(m: EditView.Mode, g: Group = Group.TOOLS) {
        val sameTarget = editMode == m && (m == EditView.Mode.FRAME || editGroup == g)
        if (sameTarget) {
            stopEdit()
            toast("Đã lưu")
            return
        }
        if (runner.state != GestureRunner.State.IDLE) runner.stop()
        var ev = edit
        if (ev == null) {
            val (w, h) = screenSize()
            ev = EditView(service, cal, w, h)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            wm.addView(ev, lp)
            edit = ev
            bringPanelToFront()
        } else {
            ev.commit() // giữ thay đổi của chế độ trước khi chuyển
        }
        ev.switchTo(m, g)
        editMode = m
        editGroup = if (m == EditView.Mode.POINTS) g else null
        refreshLabels()
    }

    private fun stopEdit() {
        edit?.let {
            it.commit()
            try { wm.removeView(it) } catch (_: IllegalArgumentException) { }
        }
        edit = null
        editMode = null
        editGroup = null
        refreshLabels()
    }

    /** Cửa sổ thêm sau nằm trên cùng, nên gắn lại bảng điều khiển để nó không bị lớp căn che. */
    private fun bringPanelToFront() {
        val p = panel ?: return
        val lp = panelLp ?: return
        try { wm.removeViewImmediate(p) } catch (_: IllegalArgumentException) { }
        wm.addView(p, lp)
    }

    // ---------- tiện ích ----------

    private fun dpi(v: Int) = (v * dp).toInt()

    private fun toast(msg: String) = Toast.makeText(service, msg, Toast.LENGTH_SHORT).show()

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
}
