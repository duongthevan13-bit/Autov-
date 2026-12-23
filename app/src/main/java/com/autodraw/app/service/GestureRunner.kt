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
    data class CheckColor(val x: Float, val y: Float, val rgb: Int) : Step()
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
     * Đổ màu có kiểm tra: chụp màn hình trước, bấm [fill], chụp lại. Nếu màu ở các điểm [watch]
     * (nằm ngoài mảng cần đổ) bị đổi tức là sơn đã tràn: bấm [undo] để hoàn tác rồi chèn [fallback]
     * (tô mảng đó bằng từng nét) vào đầu hàng đợi.
     */
    data class GuardedFill(
        val fill: PointF,
        val watch: List<PointF>,
        val undo: PointF?,
        /** Chỉ được tính khi sơn thật sự tràn (để bước chuẩn bị không bị chậm). */
        val fallback: () -> List<Step>
    ) : Step()
}

/** Chi phí ước tính (ms) của một bước, cùng công thức với DrawPlan.estimateMs: thời lượng + ~80ms trễ. */
fun stepCostMs(step: Step, strokeScale: Float = 1f): Long = 80L + when (step) {
    is Step.Stroke -> if (step.seg != null) (step.durationMs * strokeScale.coerceIn(0.5f, 3f)).toLong() else step.durationMs
    is Step.Wait -> step.ms
    is Step.Tap -> 40L
    is Step.CheckColor -> 700L
    is Step.Part -> 0L
    is Step.Load -> 0L
    is Step.NextTab -> 1500L
    is Step.GuardedFill -> 1800L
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

    /** Số lần đổ màu bị tràn trong lượt này (đã hoàn tác và tô lại bằng nét). */
    var fillLeaks = 0
        private set

    private var queuedMs = 0L
    private var curCost = 0L
    private var curStartedAt = 0L
    /** Hệ số chỉ được thay đổi giữa hai lượt vẽ để tổng thời gian của một lượt luôn nhất quán. */
    private var strokeScale = DrawPlan.strokeTimeScale(service)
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
        strokeScale = DrawPlan.strokeTimeScale(service)
        measuredStrokeMs = 0L
        predictedStrokeMs = 0L
        measuredStrokeCount = 0
        colorChecks = 0
        colorMismatch = 0
        colorDiffSum = 0
        fillLeaks = 0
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
            is Step.GuardedFill -> handler.postDelayed({ guardedFill(step, gen) }, 300L)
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
                val path = Path().apply { moveTo(step.x, step.y) }
                dispatch(step, gen, path, TAP_MS)
            }
            is Step.Stroke -> {
                val pts = step.points
                if (pts.isEmpty()) {
                    handler.post { onStepDone(gen, step, true) }
                } else {
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                    }
                                        dispatch(step, gen, path, step.durationMs.coerceAtLeast(1L))
                }
            }
        }
    }

    /** Bấm một điểm rồi gọi [then] (dù xong hay bị huỷ). */
    private fun tapThen(p: PointF, then: () -> Unit) {
        val path = Path().apply { moveTo(p.x, p.y) }
        dispatchThen(path, TAP_MS, then)
    }

    private fun colorAt(bmp: Bitmap, p: PointF): Int =
        bmp.getPixel(p.x.toInt().coerceIn(0, bmp.width - 1), p.y.toInt().coerceIn(0, bmp.height - 1))

    private fun colorDiff(a: Int, b: Int): Int =
        Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b)) +
            Math.abs(Color.blue(a) - Color.blue(b))

    /** Xong bước đổ: nếu cần thì chèn các nét tô thay thế vào đầu hàng đợi. */
    private fun finishFill(step: Step.GuardedFill, gen: Int, useFallback: Boolean) {
        if (gen == generation && useFallback) {
            val fb = try { step.fallback() } catch (e: Throwable) { emptyList() }
            if (fb.isNotEmpty()) {
                queue.addAll(0, fb)
                val add = fb.sumOf { stepCostMs(it, strokeScale) }
                queuedMs += add
                totalMs += add
            }
        }
        onStepDone(gen, step, true)
    }

    private fun guardedFill(step: Step.GuardedFill, gen: Int) {
        val svc = service as? AutoDrawService
        if (gen != generation) {
            onStepDone(gen, step, true)
            return
        }
        // Không chụp được màn hình (hoặc không có điểm canh): đổ như cũ, không kiểm tra.
        if (svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || step.watch.isEmpty()) {
            tapThen(step.fill) { handler.postDelayed({ onStepDone(gen, step, true) }, 500L) }
            return
        }
        svc.grabScreen { before ->
            if (gen != generation) {
                before?.recycle()
                onStepDone(gen, step, true)
                return@grabScreen
            }
            val base = before?.let { b -> IntArray(step.watch.size) { colorAt(b, step.watch[it]) } }
            before?.recycle()
            tapThen(step.fill) {
                handler.postDelayed({
                    svc.grabScreen { after ->
                        if (gen != generation) {
                            after?.recycle()
                            onStepDone(gen, step, true)
                            return@grabScreen
                        }
                        var leak = false
                        if (after != null && base != null) {
                            for (i in step.watch.indices) {
                                if (colorDiff(colorAt(after, step.watch[i]), base[i]) > LEAK_TOLERANCE) leak = true
                            }
                        }
                        after?.recycle()
                        if (!leak) {
                            onStepDone(gen, step, true)
                            return@grabScreen
                        }
                        fillLeaks++
                        val u = step.undo
                        if (u != null) {
                            // Hoàn tác nét đổ vừa rồi, rồi tô mảng này bằng từng nét.
                            tapThen(u) { handler.postDelayed({ finishFill(step, gen, true) }, 700L) }
                        } else {
                            finishFill(step, gen, true)
                        }
                    }
                }, 700L)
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
                    val path = Path().apply { moveTo(w * 0.85f, step.y); lineTo(w * 0.30f, step.y) }
                    dispatchThen(path, 350L) { handler.postDelayed({ nextTab(step, gen, 1) }, 500L) }
                }
                else -> tapTab(step, gen, Math.min(right + 45f, w * 0.94f))
            }
        }
    }

    private fun tapTab(step: Step.NextTab, gen: Int, x: Float) {
        val path = Path().apply { moveTo(x, step.y) }
        dispatch(step, gen, path, TAP_MS)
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
    private fun dispatchThen(path: Path, durationMs: Long, then: () -> Unit) {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val ok = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = then()
            override fun onCancelled(gestureDescription: GestureDescription?) = then()
        }, handler)
        if (!ok) handler.post { then() }
    }

    private fun checkColor(step: Step.CheckColor, gen: Int) {
        val svc = service as? AutoDrawService
        if (gen != generation || svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onStepDone(gen, step, true)
            return
        }
        svc.grabScreen { bmp ->
            if (bmp != null) {
                if (gen == generation) {
                    val x = step.x.toInt().coerceIn(0, bmp.width - 1)
                    val y = step.y.toInt().coerceIn(0, bmp.height - 1)
                    val px = bmp.getPixel(x, y)
                    val d = Math.abs(Color.red(px) - Color.red(step.rgb)) +
                        Math.abs(Color.green(px) - Color.green(step.rgb)) +
                        Math.abs(Color.blue(px) - Color.blue(step.rgb))
                    colorChecks++
                    colorDiffSum += d
                    if (d > COLOR_TOLERANCE) colorMismatch++
                }
                bmp.recycle()
            }
            onStepDone(gen, step, true)
        }
    }

    private fun dispatch(step: Step, gen: Int, path: Path, durationMs: Long) {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                onStepDone(gen, step, true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                onStepDone(gen, step, false)
            }
        }, handler)
        if (!accepted) handler.post { onStepDone(gen, step, false) }
    }

    private fun onStepDone(gen: Int, step: Step, success: Boolean) {
        // Callback đến muộn từ lượt cũ tuyệt đối không được đụng vào trạng thái lượt mới.
        if (gen != generation || inFlightGeneration != gen) return

        inFlight = false
        inFlightGeneration = -1
        curCost = 0L

        if (success) {
            retries = 0
            if (state == State.RUNNING && step is Step.Stroke && step.seg != null) {
                measuredStrokeMs += (SystemClock.elapsedRealtime() - curStartedAt).coerceAtLeast(1L)
                predictedStrokeMs += stepCostMs(step, strokeScale)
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

    /** Lưu hiệu chuẩn khi lượt vẽ hoàn tất; không học từ lượt bị người dùng dừng giữa chừng. */
    private fun saveStrokeCalibration() {
        if (measuredStrokeCount < 8 || predictedStrokeMs <= 0L) return
        val observed = (measuredStrokeMs.toDouble() / predictedStrokeMs.toDouble()).toFloat()
            .coerceIn(0.5f, 3f)
        val updated = (strokeScale * 0.65f + observed * 0.35f).coerceIn(0.5f, 3f)
        service.applicationContext.getSharedPreferences("draw_timing", android.content.Context.MODE_PRIVATE)
            .edit().putFloat("stroke_scale", updated).apply()
    }

    private companion object {
        const val TAP_MS = 40L
        const val GAP_MS = 30L
        const val MAX_RETRIES = 10
        /** Tổng chênh lệch R+G+B (0..765) cho phép giữa màu mong muốn và màu đọc được. */
        const val COLOR_TOLERANCE = 90
        /** Tổng chênh R+G+B ở một điểm canh để coi là sơn đã tràn tới đó. */
        const val LEAK_TOLERANCE = 30
    }
}
