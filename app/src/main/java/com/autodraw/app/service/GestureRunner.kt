package com.autodraw.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Color
import android.graphics.PointF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.shizuku.ShizukuInput

/** Một bước thao tác tự động. Toạ độ tính bằng pixel màn hình. */
sealed class Step {
    data class Tap(val x: Float, val y: Float) : Step()
    /** [seg]/[rgb] chỉ có ở nét vẽ ảnh thật: dùng để bảng xem trước tô dần phần đã vẽ xong. */
    data class Stroke(
        val points: List<PointF>,
        val durationMs: Long,
        val seg: ImagePlanner.Seg? = null,
        val rgb: Int = 0,
        /** Số hàng lưới mà nét này phủ (nét cọ to phủ nhiều hàng). */
        val rows: Int = 1
    ) : Step()
    data class Wait(val ms: Long) : Step()
    /** Chụp màn hình, đọc màu tại (x, y) và so với [rgb] mong muốn. Không chạm gì lên màn hình. */
    class CheckColor(
        val x: Float, val y: Float, val rgb: Int,
        /** minX, maxX, y của 3 thanh H, S, V. */
        val bars: FloatArray,
        /** Vị trí H, S, V đã kéo (0..1). */
        val hsv: FloatArray
    ) : Step()
    /** Đánh dấu bắt đầu phần [index] (khi chia ảnh): không chạm gì lên màn hình, chỉ để cửa sổ xem đổi sang phần đó. */
    data class Part(val index: Int) : Step()
    /** Xin các bước của phần [index] (xử lý khi tới lượt, để không dựng sẵn cả ảnh vào bộ nhớ). */
    data class Load(val index: Int) : Step()
    /**
     * Chuyển sang tab bộ phận kế tiếp: chụp màn hình, tìm ô xanh đang chọn ở hàng [y], bấm ngay bên phải nó.
     * Không chụp được thì bấm tại [fallbackX].
     */
    data class NextTab(val y: Float, val fallbackX: Float) : Step()
    /**
     * Chụp màn hình, so từng ô của khung vẽ với màu phải có ([expected], 0 = không kiểm tra).
     * Ô nào còn hở hoặc sai màu thì [repair] tạo các bước tô bù, rồi kiểm tra lại (tối đa MAX_PASSES lần).
     */
    class Verify(
        val expected: IntArray,
        val gridW: Int,
        val gridH: Int,
        val canvas: android.graphics.RectF,
        val repair: (bad: BooleanArray) -> List<Step>,
        val pass: Int = 1
    ) : Step()
}


/** 75 giây → "01:15"; từ 1 giờ trở lên → "1:02:03". */
fun formatDuration(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/**
 * Chạy tuần tự danh sách [Step] bằng dispatchGesture. Hỗ trợ tạm dừng / tiếp tục / dừng khẩn cấp.
 * Mọi hàm phải gọi trên main thread.
 */
class GestureRunner(private val service: AccessibilityService) {

    enum class State { IDLE, RUNNING, PAUSED }

    var state: State = State.IDLE
        private set
    var onStateChanged: ((State) -> Unit)? = null

    /** Gọi (main thread) mỗi khi một bước chạy xong thành công. */
    var onStepCompleted: ((Step) -> Unit)? = null

    /** Cung cấp các bước của phần [index]; phải gọi lại `deliver` (trên main thread) khi xong. Null = không chia phần. */
    var partProvider: ((index: Int, deliver: (List<Step>) -> Unit) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Step>()
    private var inFlight = false
    /** Lượt chạy sở hữu cử chỉ đang bay; callback cũ không được phép mở khoá lượt mới. */
    private var inFlightGeneration = -1
    private var generation = 0
    private var retries = 0

    /** Lỗi gần nhất nếu Android liên tục từ chối một cử chỉ. */
    var lastError: String? = null
        private set

    /** Tổng thời gian ước tính của lượt chạy hiện tại (ms). */
    var totalMs = 0L
        private set

    /** Số thứ tự lượt chạy, tăng mỗi lần [start]. */
    var runId = 0
        private set

    /** true nếu lượt chạy gần nhất đã chạy hết bước (không phải bị dừng tay). */
    var finished = false
        private set

    /** Kết quả kiểm màu của lượt chạy hiện tại: số lần chụp đọc được, số lần lệch màu, tổng độ lệch. */
    var colorChecks = 0
        private set
    var colorMismatch = 0
        private set
    var colorDiffSum = 0
        private set

    /** Số ô đã được tô bù trong lượt này; -1 = lần kiểm tra bị bỏ qua vì lệch quá nhiều. */
    var repairedCells = 0
        private set

    private var queuedMs = 0L
    private var curCost = 0L
    private var curStartedAt = 0L
    /** Hệ số chỉ được thay đổi giữa hai lượt vẽ để tổng thời gian của một lượt luôn nhất quán. */
    private var strokeScale = DrawPlan.strokeTimeScale(service)
    private var speed = 1
    private var measuredStrokeMs = 0L
    private var predictedStrokeMs = 0L
    private var measuredStrokeCount = 0

    /** Thời gian ước tính còn lại (ms): các bước đang chờ + phần chưa xong của bước đang chạy. */
    fun remainingMs(): Long {
        val inFlightLeft = if (curCost > 0L) {
            (curCost - (SystemClock.elapsedRealtime() - curStartedAt)).coerceAtLeast(0L)
        } else 0L
        return queuedMs + inFlightLeft
    }

    fun start(steps: List<Step>) {
        generation++
        // Huỷ trạng thái chờ của lượt cũ. Callback cũ sẽ bị loại bởi generation.
        inFlight = false
        inFlightGeneration = -1
        queue.clear()
        queue.addAll(steps)
        retries = 0
        lastError = null
        speed = DrawPlan.speedOf(service)
        strokeScale = DrawPlan.strokeTimeScale(service)
        measuredStrokeMs = 0L
        predictedStrokeMs = 0L
        measuredStrokeCount = 0
        colorChecks = 0
        colorMismatch = 0
        colorDiffSum = 0
        repairedCells = 0
        queuedMs = steps.sumOf { stepCostMs(it, strokeScale) }
        totalMs = queuedMs
        curCost = 0L
        finished = false
        runId++
        setState(State.RUNNING)
        next()
    }

    fun pause() {
        if (state == State.RUNNING) setState(State.PAUSED)
    }

    fun resume() {
        if (state == State.PAUSED) {
            setState(State.RUNNING)
            next()
        }
    }

    /** Dừng khẩn cấp: xoá hàng đợi, bỏ qua kết quả của cử chỉ đang chạy. */
    fun stop() {
        generation++
        saveStrokeCalibration()
        ShizukuInput.cancel()
        queue.clear()
        queuedMs = 0L
        curCost = 0L
        inFlight = false
        inFlightGeneration = -1
        retries = 0
        finished = false
        setState(State.IDLE)
    }

    private fun setState(s: State) {
        state = s
        onStateChanged?.invoke(s)
    }

    private fun next() {
        if (state != State.RUNNING || inFlight) return
        val step = queue.removeFirstOrNull()
        if (step == null) {
            finished = true
            saveStrokeCalibration()
            setState(State.IDLE)
            return
        }
        val cost = stepCostMs(step, strokeScale)
        queuedMs = (queuedMs - cost).coerceAtLeast(0L)
        curCost = cost
        curStartedAt = SystemClock.elapsedRealtime()
        inFlight = true
        val gen = generation
        inFlightGeneration = gen
        when (step) {
            is Step.Wait -> handler.postDelayed({ onStepDone(gen, step, true) }, step.ms)
            is Step.CheckColor -> handler.postDelayed({ checkColor(step, gen) }, 400L)
                        is Step.Part -> handler.post { onStepDone(gen, step, true) }
                        is Step.NextTab -> handler.postDelayed({ nextTab(step, gen, 0) }, 300L)
            is Step.Verify -> handler.postDelayed({ verify(step, gen) }, 1200L)
            is Step.Load -> {
                val prov = partProvider
                if (prov == null) {
                    handler.post { onStepDone(gen, step, true) }
                } else {
                    // Chờ bên ngoài xử lý phần kế tiếp (luồng nền), rồi chèn các bước vào đầu hàng đợi.
                    prov(step.index) { list ->
                        if (gen == generation) {
                            queue.addAll(0, list)
                            val add = list.sumOf { stepCostMs(it, strokeScale) }
                            queuedMs += add
                            totalMs += add
                            onStepDone(gen, step, true)
                        }
                    }
                }
            }
            is Step.Tap -> {
                dispatch(step, gen, listOf(PointF(step.x, step.y)), TAP_MS)
            }
            is Step.Stroke -> {
                val pts = step.points
                if (pts.isEmpty()) {
                                        handler.post { onStepDone(gen, step, true) }
                } else {
                    val speed = if (step.seg != null) ImageStore.shizukuSpeed(service) else 1
                    dispatch(step, gen, pts, step.durationMs.coerceAtLeast(1L), speed)
                                    }
            }
        }
    }

    private fun nextTab(step: Step.NextTab, gen: Int, attempt: Int) {
        val svc = service as? AutoDrawService
        if (gen != generation) {
            onStepDone(gen, step, true)
            return
        }
        if (svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            tapTab(step, gen, step.fallbackX)
            return
        }
        svc.grabScreen { bmp ->
            if (gen != generation) {
                bmp?.recycle()
                onStepDone(gen, step, true)
                return@grabScreen
            }
            var right = -1
            var w = 0
            if (bmp != null) {
                w = bmp.width
                right = selectedChipRight(bmp, step.y.toInt())
                bmp.recycle()
            }
            when {
                right < 0 -> tapTab(step, gen, step.fallbackX)
                right > w * 0.88f && attempt == 0 -> {
                    // Ô đang chọn sát mép phải: vuốt thanh tab sang trái cho lộ tab kế rồi dò lại.
                    val swipe = listOf(PointF(w * 0.85f, step.y), PointF(w * 0.30f, step.y))
                    dispatchThen(swipe, 350L) { handler.postDelayed({ nextTab(step, gen, 1) }, 500L) }
                }
                else -> tapTab(step, gen, Math.min(right + 45f, w * 0.94f))
            }
        }
    }

    private fun tapTab(step: Step.NextTab, gen: Int, x: Float) {
        dispatch(step, gen, listOf(PointF(x, step.y)), TAP_MS)
    }

    /** Cạnh phải của ô tab đang chọn (xanh dương) ở hàng [y]; -1 nếu không thấy. */
    private fun selectedChipRight(bmp: Bitmap, y: Int): Int {
        var right = -1
        var hits = 0
        for (yy in intArrayOf(y - 8, y, y + 8)) {
            if (yy < 0 || yy >= bmp.height) continue
            for (x in 0 until bmp.width) {
                val c = bmp.getPixel(x, yy)
                if (Color.red(c) < 60 && Color.green(c) in 110..200 && Color.blue(c) > 215) {
                    hits++
                    if (x > right) right = x
                }
            }
        }
        return if (hits >= 30) right else -1
    }

    /** Phát một cử chỉ rồi gọi [then] (dù xong hay bị huỷ). */
    private fun dispatchThen(points: List<PointF>, durationMs: Long, then: () -> Unit) {
        send(points, durationMs) { _ -> then() }
    }

    /** Gửi qua Shizuku nếu đang bật và sẵn sàng; nếu không (hoặc bị lỗi) thì dùng Trợ năng. */
    private fun send(points: List<PointF>, durationMs: Long, speed: Int = 1, done: (Boolean) -> Unit) {
        if (ImageStore.useShizuku(service) && ShizukuInput.ready) {
            val gen = generation
            // Không rút nét xuống dưới MIN_FAST_MS để HiPaint còn kịp nhận.
            val fast = (durationMs / speed).coerceAtLeast(minOf(durationMs, MIN_FAST_MS))
            ShizukuInput.gesture(points, fast) { ok ->
                if (ok || gen != generation) done(ok) else sendAccessibility(points, durationMs, done)
            }
        } else {
            sendAccessibility(points, durationMs, done)
        }
    }

    private fun sendAccessibility(points: List<PointF>, durationMs: Long, done: (Boolean) -> Unit) {
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = done(true)
            override fun onCancelled(gestureDescription: GestureDescription?) = done(false)
        }, handler)
        if (!accepted) handler.post { done(false) }
    }

    private fun verify(step: Step.Verify, gen: Int) {
        val svc = service as? AutoDrawService
        if (gen != generation || svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onStepDone(gen, step, true)
            return
        }
        svc.grabScreen { bmp ->
            if (bmp != null && gen == generation) {
                val gw = step.gridW
                val gh = step.gridH
                val e = step.expected
                val bad = BooleanArray(gw * gh)
                var checked = 0
                var wrong = 0
                // Chỉ xét ô nằm sâu trong một mảng cùng màu, để không tô lem sang mảng bên cạnh.
                for (y in VERIFY_MARGIN until gh - VERIFY_MARGIN) for (x in VERIFY_MARGIN until gw - VERIFY_MARGIN) {
                    val i = y * gw + x
                    val want = e[i]
                    if (want == 0) continue
                    var inside = true
                    var d = 1
                    while (inside && d <= VERIFY_MARGIN) {
                        inside = e[i - d] == want && e[i + d] == want && e[i - d * gw] == want && e[i + d * gw] == want
                        d++
                    }
                    if (!inside) continue
                    checked++
                    val sx = (step.canvas.left + (x + 0.5f) * step.canvas.width() / gw).toInt().coerceIn(0, bmp.width - 1)
                    val sy = (step.canvas.top + (y + 0.5f) * step.canvas.height() / gh).toInt().coerceIn(0, bmp.height - 1)
                    val px = bmp.getPixel(sx, sy)
                    val diff = Math.abs(Color.red(px) - Color.red(want)) +
                        Math.abs(Color.green(px) - Color.green(want)) +
                        Math.abs(Color.blue(px) - Color.blue(want))
                    if (diff > VERIFY_TOLERANCE) {
                        bad[i] = true
                        wrong++
                    }
                }
                // Sai quá nhiều thường là do bảng che khung hoặc căn sai: không tô bù để khỏi phá tranh.
                if (wrong > checked * 0.3f) {
                    repairedCells = -1
                } else if (wrong > 0) {
                    val fix = ArrayList(step.repair(bad))
                    if (fix.isNotEmpty()) {
                        if (step.pass < MAX_PASSES) {
                            fix.add(Step.Verify(e, gw, gh, step.canvas, step.repair, step.pass + 1))
                        }
                        repairedCells = repairedCells.coerceAtLeast(0) + wrong
                        queue.addAll(0, fix)
                        val add = fix.sumOf { stepCostMs(it, strokeScale) }
                        queuedMs += add
                        totalMs += add
                    }
                }
            }
            bmp?.recycle()
                        onStepDone(gen, step, true)
        }
    }

    /**
     * Đọc màu trong ô xem trước; nếu lệch thì kéo bù 3 thanh H/S/V rồi đọc lại (tối đa COLOR_FIXES lần).
     * [set] = vị trí thanh đang đặt; [best]/[bestD] = vị trí cho màu gần đúng nhất đã thử.
     */
    private fun checkColor(
        step: Step.CheckColor, gen: Int,
        tries: Int = 0, set: FloatArray = step.hsv.copyOf(),
        best: FloatArray = step.hsv.copyOf(), bestD: Int = Int.MAX_VALUE
    ) {
        val svc = service as? AutoDrawService
        if (gen != generation || svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onStepDone(gen, step, true)
            return
        }
        svc.grabScreen { bmp ->
            if (bmp == null || gen != generation) {
                bmp?.recycle()
                onStepDone(gen, step, true)
                return@grabScreen
            }
            val px = bmp.getPixel(
                step.x.toInt().coerceIn(0, bmp.width - 1), step.y.toInt().coerceIn(0, bmp.height - 1)
            )
            bmp.recycle()
            val d = Math.abs(Color.red(px) - Color.red(step.rgb)) +
                Math.abs(Color.green(px) - Color.green(step.rgb)) +
                Math.abs(Color.blue(px) - Color.blue(step.rgb))

            fun finish(diff: Int) {
                colorChecks++
                colorDiffSum += diff
                if (diff > COLOR_TOLERANCE) colorMismatch++
                onStepDone(gen, step, true)
            }

            // Lệch quá nhiều thì có lẽ đọc nhầm chỗ (chưa căn đúng ô xem trước): không kéo bù.
            if (tries == 0 && (d <= COLOR_GOOD || d > COLOR_UNREADABLE)) {
                finish(d)
            } else if (d >= bestD) {
                // Kéo bù không tốt hơn: trả về vị trí tốt nhất.
                drag(step.bars, set, best, gen, 0) { finish(bestD) }
            } else if (d <= COLOR_GOOD || tries >= COLOR_FIXES) {
                finish(d)
            } else {
                val want = FloatArray(3)
                val got = FloatArray(3)
                Color.colorToHSV(step.rgb, want)
                Color.colorToHSV(px, got)
                var dh = (want[0] - got[0]) / 360f
                if (dh > 0.5f) dh -= 1f
                if (dh < -0.5f) dh += 1f
                // Màu gần xám thì sắc độ đọc được không đáng tin.
                if (want[1] < 0.15f || got[1] < 0.15f) dh = 0f
                val next = floatArrayOf(
                    (set[0] + dh).coerceIn(0f, 1f),
                    (set[1] + want[1] - got[1]).coerceIn(0f, 1f),
                    (set[2] + want[2] - got[2]).coerceIn(0f, 1f)
                )
                drag(step.bars, set, next, gen, 0) {
                    // Android giới hạn tần suất chụp màn hình nên chờ hơn 1 giây.
                    handler.postDelayed({ checkColor(step, gen, tries + 1, next, set, d) }, 1100L)
                }
            }
        }
    }

    /** Kéo lần lượt các thanh cần đổi từ [from] sang [to], theo thứ tự S, V, H. */
    private fun drag(bars: FloatArray, from: FloatArray, to: FloatArray, gen: Int, n: Int, then: () -> Unit) {
        if (n >= 3 || gen != generation) {
            then()
            return
        }
        val i = (n + 1) % 3
        if (Math.abs(to[i] - from[i]) < 0.003f) {
            drag(bars, from, to, gen, n + 1, then)
            return
        }
        val min = bars[3 * i]
        val max = bars[3 * i + 1]
        val y = bars[3 * i + 2]
        val start = if (to[i] > 0.5f) to[i] - 0.08f else to[i] + 0.08f
        dispatchThen(listOf(PointF(min + (max - min) * start, y), PointF(min + (max - min) * to[i], y)), 300L) {
            handler.postDelayed({ drag(bars, from, to, gen, n + 1, then) }, 150L)
        }
    }

    private fun dispatch(step: Step, gen: Int, points: List<PointF>, durationMs: Long, speed: Int = 1) {
        send(points, durationMs, speed) { ok -> onStepDone(gen, step, ok) }
    }

    private fun onStepDone(gen: Int, step: Step, success: Boolean) {
        // Callback đến muộn từ lượt cũ tuyệt đối không được đụng vào trạng thái lượt mới.
        if (gen != generation || inFlightGeneration != gen) return

        inFlight = false
        inFlightGeneration = -1
        curCost = 0L

        if (success) {
            retries = 0
            // Đo mọi bước (nét, mở bảng màu, chờ) để tỉ lệ sát với cả lượt vẽ.
            if (state == State.RUNNING && step !is Step.Load) {
                measuredStrokeMs += SystemClock.elapsedRealtime() - curStartedAt + GAP_MS
                predictedStrokeMs += DrawPlan.baseCostMs(step, speed)
                measuredStrokeCount++
            }
            onStepCompleted?.invoke(step)
        } else if (retries < MAX_RETRIES) {
            retries++
            queue.addFirst(step)
            queuedMs += stepCostMs(step, strokeScale)
        } else {
            // Không báo hoàn thành giả khi một nét không thể gửi tới Android.
            lastError = "Android đã từ chối nét vẽ sau ${MAX_RETRIES + 1} lần thử. Hãy kiểm tra quyền Trợ năng và thử lại."
            queue.clear()
            queuedMs = 0L
            curCost = 0L
            finished = false
            setState(State.IDLE)
            return
        }

        if (state == State.RUNNING) handler.postDelayed({ next() }, GAP_MS)
    }

    private fun stepCostMs(step: Step, factor: Float): Long =
        (DrawPlan.baseCostMs(step, speed) * factor).toLong()

    /** Lưu tỉ lệ thời gian thật / tính toán (kể cả lượt dừng giữa chừng, nếu đã đủ dài). */
    private fun saveStrokeCalibration() {
        if (measuredStrokeCount < 50 || predictedStrokeMs <= 0L) return
        val observed = (measuredStrokeMs.toDouble() / predictedStrokeMs.toDouble()).toFloat()
        DrawPlan.saveTimeScale(service, speed, observed)
        measuredStrokeCount = 0
    }

    private companion object {
        const val TAP_MS = 40L
        const val MIN_FAST_MS = 24L
        const val GAP_MS = 30L
        const val MAX_RETRIES = 10
        const val MAX_PASSES = 3
        const val VERIFY_MARGIN = 1
        const val VERIFY_TOLERANCE = 50
        /** Tổng chênh lệch R+G+B (0..765) cho phép giữa màu mong muốn và màu đọc được. */
        const val COLOR_TOLERANCE = 90
        private const val COLOR_GOOD = 18
        private const val COLOR_UNREADABLE = 200
        private const val COLOR_FIXES = 0 // tắt tự kéo bù màu: làm màu lệch nặng hơn
    }
}
