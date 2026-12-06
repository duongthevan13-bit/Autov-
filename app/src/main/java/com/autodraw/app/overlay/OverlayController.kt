package com.autodraw.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import com.autodraw.app.service.BodyKind
import com.autodraw.app.service.BodyPlanner
import com.autodraw.app.service.DrawPlan
import com.autodraw.app.service.PartPlanner
import com.autodraw.app.service.AutoDrawService
import com.autodraw.app.service.GestureRunner
import com.autodraw.app.service.Step
import com.autodraw.app.service.TestPlans
import com.autodraw.app.service.formatDuration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private lateinit var timeView: TextView
    private lateinit var collapseBtn: Button
    private var tabBtns: List<Button> = emptyList()
    private var tabRow: View? = null
    private var subRows: List<View> = emptyList()
    private var bodyBtns: List<Button> = emptyList()
    private var openTab = 1 // nhóm đang mở: 0 Thử, 1 Vẽ, 2 Xem, 3 Căn (-1 = đóng hết)
    private var collapsed = false

    // đồng hồ chạy: dừng khi tạm dừng, chạy tiếp khi tiếp tục
    private val ui = Handler(Looper.getMainLooper())
    private var lastState = GestureRunner.State.IDLE
    private var lastRunId = 0
    private var elapsedMs = 0L
    private var markAt = 0L
    private var frozenRemaining = 0L
    private var endedFinished: Boolean? = null
    private val tick = object : Runnable {
        override fun run() {
            if (panel == null || runner.state != GestureRunner.State.RUNNING) return
            refreshState()
            ui.postDelayed(this, 1000L)
        }
    }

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
        runner.onStateChanged = { onRunnerState() }
        refreshState()
    }

    fun hide() {
        stopTicking()
        runner.onStateChanged = null
        runner.onStepCompleted = null
        runner.partProvider = null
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
        collapseBtn = button("▾ Thu gọn") { toggleCollapsed() }
        val headerRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(headerView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(collapseBtn)
        }
        root.addView(headerRow)

        timeView = TextView(service).apply {
            setTextColor(0xFFB2FF59.toInt())
            textSize = 12f
            setPadding(dpi(6), 0, dpi(6), dpi(4))
            visibility = View.GONE
        }
        root.addView(timeView)

        pauseBtn = button("⏸ Tạm dừng") { togglePause() }
        frameBtn = button("🖼 Khung + bóng") { toggleFrame() }
        groupBtns = Group.values().associateWith { g ->
            button(g.short) { toggleEdit(EditView.Mode.POINTS, g) }
        }

        val testRow = row(
            button("Vẽ thử") { runDrawTest() },
            button("Thử nút") { runButtonTest() },
            button("Thử lớp") { runLayerTest() },
            button("Thử cọ") { runBrushTest() }
        )
        val runRow = row(button("🎨 Vẽ ảnh") { runImage() }, pauseBtn, button("⏹ Dừng") { runner.stop() })
        val viewRow = row(frameBtn, button("Ẩn") { hide() })
        val groupRow = row(*groupBtns.values.toTypedArray())

        // 4 nhóm: bấm tên nhóm để mở / đóng các nút của nhóm đó cho gọn.
        bodyBtns = listOf("Ảnh thường", "👕 Áo", "👖 Quần", "🙂 Đầu").mapIndexed { i, t -> button(t) { setBodyMode(i) } }
        val bodyRow = row(*bodyBtns.toTypedArray())
        val drawGroup = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            addView(runRow)
            addView(bodyRow)
        }
        subRows = listOf(testRow, drawGroup, viewRow, groupRow)
        val tabNames = listOf("🧪 Thử", "🎨 Vẽ", "🖼 Khung", "🎯 Căn")
        tabBtns = tabNames.mapIndexed { i, t -> button(t) { selectTab(i) } }
        val tr = row(*tabBtns.toTypedArray())
        tabRow = tr
        root.addView(tr)
        for (r in subRows) root.addView(r)
        applyCollapsed()
        refreshViewLabels()
        return root
    }

    private fun button(label: String, onClick: () -> Unit) = Button(service).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = rounded(0xFF37474F.toInt(), 8)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dpi(8), dpi(6), dpi(8), dpi(6))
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
        headerView.text = "⠿ VẼ TRANH AUTU · $s"
        pauseBtn.text = if (runner.state == GestureRunner.State.PAUSED) "▶ Tiếp tục" else "⏸ Tạm dừng"

        val now = SystemClock.elapsedRealtime()
        val info: String? = when (runner.state) {
            GestureRunner.State.RUNNING -> {
                val el = elapsedMs + (now - markAt)
                val rem = currentRemaining(el)
                "⏱ Còn ${formatDuration(rem)} · xong lúc ${clock(System.currentTimeMillis() + rem)}\n" +
                    "Đã chạy ${formatDuration(el)}"
            }
            GestureRunner.State.PAUSED ->
                "⏸ Đã dừng giờ · còn ${formatDuration(frozenRemaining)}\nĐã chạy ${formatDuration(elapsedMs)}"
            GestureRunner.State.IDLE -> when (endedFinished) {
                true -> "✅ Hoàn thành · mất ${formatDuration(elapsedMs)}"
                false -> "⏹ Đã dừng · đã chạy ${formatDuration(elapsedMs)}"
                null -> null
            }
        }
        timeView.visibility = if (info == null) View.GONE else View.VISIBLE
        timeView.text = info ?: ""
    }

    /** Theo dõi đổi trạng thái của runner để chạy / dừng / chạy tiếp đồng hồ. */
    private fun onRunnerState() {
        val now = SystemClock.elapsedRealtime()
        when (runner.state) {
            GestureRunner.State.RUNNING -> {
                if (runner.runId != lastRunId) {
                    lastRunId = runner.runId
                    elapsedMs = 0L
                    endedFinished = null
                }
                markAt = now
                startTicking()
            }
            GestureRunner.State.PAUSED -> {
                if (lastState == GestureRunner.State.RUNNING) elapsedMs += now - markAt
                markAt = now
                frozenRemaining = currentRemaining(elapsedMs)
                stopTicking()
            }
            GestureRunner.State.IDLE -> {
                if (lastState == GestureRunner.State.RUNNING) elapsedMs += now - markAt
                endedFinished = runner.finished
                if (runner.colorChecks > 0) {
                    val avg = runner.colorDiffSum / runner.colorChecks
                    toast("Kiểm màu: ${runner.colorMismatch}/${runner.colorChecks} màu lệch (lệch TB $avg/765)")
                }
                stopTicking()
            }
        }
        lastState = runner.state
        refreshState()
    }

    /** Thời gian còn lại, nhân hệ số tốc độ thực tế so với ước tính (sau 30 giây đầu) cho sát hơn. */
    private fun currentRemaining(elapsed: Long): Long {
        val rem = runner.remainingMs()
        val done = runner.totalMs - rem
        val ratio = if (done > 30_000L) (elapsed.toDouble() / done).coerceIn(0.5, 3.0) else 1.0
        return (rem * ratio).toLong()
    }

    private fun startTicking() {
        ui.removeCallbacks(tick)
        ui.postDelayed(tick, 1000L)
    }

    private fun stopTicking() = ui.removeCallbacks(tick)

    private fun clock(t: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

    // ---------- thu gọn menu ----------

    private fun toggleCollapsed() {
        if (!collapsed) stopEdit() // lưu phần đang căn trước khi ẩn các nút
        collapsed = !collapsed
        applyCollapsed()
    }

    private fun selectTab(i: Int) {
        stopEdit() // lưu phần đang căn trước khi đổi nhóm
        openTab = if (openTab == i) -1 else i
        applyCollapsed()
    }

    private fun applyCollapsed() {
        tabRow?.visibility = if (collapsed) View.GONE else View.VISIBLE
        subRows.forEachIndexed { i, v -> v.visibility = if (!collapsed && i == openTab) View.VISIBLE else View.GONE }
        tabBtns.forEachIndexed { i, b -> b.background = rounded(if (i == openTab) 0xFF00897B.toInt() else 0xFF37474F.toInt(), 8) }
        collapseBtn.text = if (collapsed) "▸ Mở" else "▾ Thu gọn"
        val p = panel
        val lp = panelLp
        if (p != null && lp != null) {
            try { wm.updateViewLayout(p, lp) } catch (_: IllegalArgumentException) { }
        }
    }

    private fun refreshLabels() {
        if (panel == null) return
        frameBtn.text = if (editMode == EditView.Mode.FRAME) "💾 Lưu khung" else "🖼 Khung + bóng"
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

    /** Vẽ thử: hoa văn tròn nét đen vẽ bằng các nét liền, khoảng 20 giây. */
    private fun runDrawTest() {
        stopEdit()
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val steps = TestPlans.drawTest(px)
        runner.partProvider = null
        toast("Vẽ thử: nét đen, khoảng ${DrawPlan.estimateMs(steps) / 1000} giây")
        runner.start(steps)
    }

    private fun runButtonTest() {
        stopEdit()
        val (w, h) = screenSize()
        runner.start(TestPlans.buttonTest(cal, w, h))
    }

    /** Kết quả xử lý ảnh: kế hoạch, danh sách bước vẽ và khung canvas (px). */
    private class Built(
        val plan: ImagePlanner.Plan,
        val steps: List<Step>,
        val canvasPx: RectF,
        val session: PartPlanner.Session
    )

    /** Đọc ảnh đã chọn, xử lý ở luồng nền, rồi gọi [onDone] trên main thread. */
    private fun buildAsync(testBmp: Bitmap? = null, onDone: (Built) -> Unit) {
        val bmp = testBmp ?: ImageStore.load(service)
        if (bmp == null) {
            toast("Chưa chọn ảnh: mở app VẼ TRANH AUTU, bấm \"3. Chọn ảnh\"")
            return
        }
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val detail = ImageStore.detail(service)
        val fit = ImageStore.fit(service)
        val progressive = ImageStore.progressive(service)
        val auto = ImageStore.strokeAuto(service)
        val brushMax = ImageStore.brushMaxPx(service)
        val parts = if (testBmp != null) 1 else ImageStore.parts(service)
        val maxQ = if (testBmp != null) false else ImageStore.maxQuality(service)
        Thread {
            try {
                val rows = ImagePlanner.effectiveRows(progressive, px.height())
                val session = PartPlanner.Session(bmp, cal, w, h, px, detail, fit, rows, auto, brushMax, parts, maxQ)
                val (plan, steps) = session.stepsFor(0)
                ui.post { if (panel != null) onDone(Built(plan, steps, px, session)) }
            } catch (e: Throwable) {
                ui.post { toast("Lỗi xử lý ảnh (có thể thiếu RAM): giảm Progressive / Độ chi tiết") }
            }
        }.start()
    }
    
    /** Chọn kiểu vẽ: 0 = ảnh thường, 1 = Áo, 2 = Quần, 3 = Đầu (vẽ theo từng tab bộ phận của HiPaint). */
    private fun setBodyMode(mode: Int) {
        ImageStore.setBodyMode(service, mode)
        refreshViewLabels()
        toast(
            if (mode == 0) "Vẽ ảnh thường"
            else "${BodyKind.values()[mode - 1].label}: mở màn hình này trong HiPaint, để tab đầu tiên đang chọn, rồi bấm \"Vẽ ảnh\""
        )
    }

    /** Phân tích ảnh 2D, cắt theo vùng từng bộ phận và vẽ dần từng tab (chuyển tab giữa các phần). */
    private fun runBody() {
        val kind = BodyKind.values()[ImageStore.bodyMode(service) - 1]
        val bmp = ImageStore.load(service)
        if (bmp == null) {
            toast("Chưa chọn ảnh: mở app, bấm \"3. Chọn ảnh\"")
            return
        }
        toast("Đang phân tích ảnh (${kind.label})…")
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val detail = ImageStore.detail(service)
        val progressive = ImageStore.progressive(service)
        val auto = ImageStore.strokeAuto(service)
        val brushMax = ImageStore.brushMaxPx(service)
        val maxQ = ImageStore.maxQuality(service)
        Thread {
            try {
                val rows = ImagePlanner.effectiveRows(progressive, px.height())
                val session = BodyPlanner.Session(bmp, cal, w, h, px, kind, detail, rows, auto, brushMax, maxQ)
                val (_, steps) = session.stepsFor(0)
                ui.post {
                    if (panel == null) return@post
                    val minutes = Math.round(DrawPlan.estimateMs(steps) * session.count / 60000.0).coerceAtLeast(1L)
                    toast("${kind.label}: ${session.count} tab, khoảng $minutes phút")
                    runner.partProvider = { index, deliver ->
                        Thread {
                            try {
                                val (_, next) = session.stepsFor(index)
                                ui.post { deliver(next) }
                            } catch (e: Throwable) {
                                ui.post {
                                    toast("Lỗi xử lý tab ${index + 1} (thiếu RAM?): đã dừng")
                                    runner.stop()
                                }
                            }
                        }.start()
                    }
                    runner.start(steps)
                }
            } catch (e: Throwable) {
                ui.post { toast("Lỗi phân tích ảnh (thiếu RAM?): giảm Progressive hoặc tắt MAX") }
            }
        }.start()
    }

    private fun runImage() {
        stopEdit()
        if (ImageStore.bodyMode(service) != 0) {
            runBody()
            return
        }
        toast("Đang xử lý ảnh…")
        buildAsync { b ->
            refreshViewLabels()
            val n = b.session.count
            val totalMs = DrawPlan.estimateMs(b.steps) * n + b.session.frameOverheadMs()
            val minutes = Math.round(totalMs / 60000.0).coerceAtLeast(1L)
            val partsNote = if (n > 1) "$n phần, " else ""
            toast("$partsNote${DrawPlan.drawStrokeCount(b.steps)} nét/phần, khoảng $minutes phút")
            // Các phần sau được xử lý khi tới lượt, ở luồng nền.
            runner.partProvider = { index, deliver ->
                Thread {
                    try {
                        val (_, steps) = b.session.stepsFor(index)
                        ui.post { deliver(steps) }
                    } catch (e: Throwable) {
                        ui.post {
                            toast("Lỗi xử lý phần ${index + 1} (thiếu RAM?): đã dừng. Tắt MAX hoặc giảm Progressive")
                            runner.stop()
                        }
                    }
                }.start()
            }
            runner.start(b.steps)
        }
    }

    // ---------- khung + bóng ----------

    private var ghostVersion = 0

    /** Một nút: bật chế độ kéo khung, có bóng ảnh nằm trong khung; bấm lại để lưu và đóng. */
    private fun toggleFrame() {
        toggleEdit(EditView.Mode.FRAME)
        if (editMode == EditView.Mode.FRAME) refreshFrameGhost()
    }

    /** Dựng lại bóng theo khung hiện tại (nhanh, lưới thô; hình dáng và vị trí giống hệt lúc vẽ). */
    private fun refreshFrameGhost() {
        val ev = edit ?: return
        if (editMode != EditView.Mode.FRAME) return
        val bmp = ImageStore.load(service)
        if (bmp == null) {
            toast("Chưa chọn ảnh: chọn ảnh trong app thì bóng sẽ hiện trong khung")
            return
        }
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val parts = ImageStore.parts(service)
        val detail = ImageStore.detail(service)
        val fit = ImageStore.fit(service)
        val my = ++ghostVersion
        Thread {
            try {
                // Bóng luôn là TOÀN BỘ ảnh trong khung; nếu chia phần thì thêm đường chia và số 1…N.
                val session = PartPlanner.Session(bmp, cal, w, h, px, detail, fit, 120, false, 0, 1, false)
                val plan = session.planOnly(0)
                val lay = ImagePlanner.layout(parts, bmp.width.toFloat() / bmp.height)
                val n = lay.first * lay.second
                val note = if (n > 1) "MAX: $n mảnh, mỗi mảnh vẽ đầy khung này trên một khung hình riêng và được đánh số 1–$n bằng bút ở góc" else ""
                val aspect = bmp.width.toFloat() / bmp.height
                ui.post { if (my == ghostVersion && edit === ev) ev.setGhost(plan.preview, note, lay.first, lay.second, aspect) }
            } catch (e: Throwable) {
                ui.post { toast("Không dựng được bóng (thiếu RAM?)") }
            }
        }.start()
    }

    private fun refreshViewLabels() {
        if (panel == null) return
        val mode = ImageStore.bodyMode(service)
        bodyBtns.forEachIndexed { i, b -> b.background = rounded(if (i == mode) 0xFF0A99FF.toInt() else 0xFF37474F.toInt(), 8) }
    }

    /** Vẽ vài nét ở các cỡ cọ khác nhau để đo và đặt đúng "Cỡ cọ tối đa" (xem README). */
    private fun runBrushTest() {
        stopEdit()
        val (w, h) = screenSize()
        val c = cal.canvas()
        val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val fr = floatArrayOf(0.1f, 0.3f, 0.6f, 1f)
        val max = ImageStore.brushMaxPx(service)
        val expect = fr.joinToString(", ") { (1 + it * (max - 1)).toInt().toString() }
        toast("Nét dự kiến dày (px): $expect — đo thực tế rồi chỉnh Cỡ cọ tối đa trong app")
        runner.start(TestPlans.brushTest(cal, w, h, px, fr))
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
            ev.onFrameReleased = { refreshFrameGhost() }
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
