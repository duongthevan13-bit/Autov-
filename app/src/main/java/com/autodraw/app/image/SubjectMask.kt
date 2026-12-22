package com.autodraw.app.image

import android.graphics.Bitmap
import android.graphics.Color
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tách chủ thể khỏi nền bằng ML Kit Subject Segmentation (cần mạng lần đầu để Google Play Services tải model).
 * Nếu lỗi hoặc chưa có model thì trả null và ImagePlanner vẽ như bình thường.
 */
object SubjectMask {
    const val OFF = 0
    const val SIMPLIFY = 1
    const val REMOVE = 2

    val MODE_NAMES = arrayOf("Tắt", "Đơn giản hoá nền", "Bỏ nền (AI)")

    @Volatile
    var mode: Int = SIMPLIFY

    @Volatile
    var lastError: String? = null

    private const val SEG_SIDE = 512
    /** Lỗi (chưa có mạng / chưa tải model) thì không thử lại trong 10 phút để không bắt người dùng chờ mỗi lần bấm Vẽ. */
    private const val RETRY_AFTER_MS = 600_000L

    /** Chờ ML Kit tối đa bấy nhiêu giây rồi bỏ qua, vẽ như bình thường. */
    private const val TIMEOUT_SEC = 6L

    private class Result(val key: Long, val w: Int, val h: Int, val conf: FloatArray)

    @Volatile
    private var cache: Result? = null

    @Volatile
    private var failedKey = 0L

    @Volatile
    private var failedAt = 0L

    private fun keyOf(b: Bitmap): Long {
        var h = b.width * 31L + b.height
        val sx = max(1, b.width / 16)
        val sy = max(1, b.height / 16)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                h = h * 131L + b.getPixel(x, y)
                x += sx
            }
            y += sy
        }
        return h
    }

    @Synchronized
    private fun get(src: Bitmap): Result? {
        val key = keyOf(src)
        cache?.let { if (it.key == key) return it }
        if (failedKey == key && System.currentTimeMillis() - failedAt < RETRY_AFTER_MS) return null

        val res = compute(src, key)
        if (res != null) {
            cache = res
        } else {
            failedKey = key
            failedAt = System.currentTimeMillis()
        }
        return res
    }

    /**
     * Tách chủ thể trước ở luồng nền (khi mở bảng điều khiển) để lúc bấm Vẽ đã có sẵn kết quả,
     * không phải chờ ML Kit nữa.
     */
    fun prefetch(src: Bitmap) {
        if (mode == OFF) return
        Thread {
            try { get(src) } catch (_: Throwable) { }
        }.start()
    }

    /** Chạy ở luồng nền (Tasks.await không được gọi ở main thread; nếu lỡ gọi sẽ trả null). */
    private fun compute(src: Bitmap, key: Long): Result? {
        val s = min(1f, SEG_SIDE.toFloat() / max(src.width, src.height))
        val small = if (s < 1f) {
            Bitmap.createScaledBitmap(
                src,
                (src.width * s).roundToInt().coerceAtLeast(1),
                (src.height * s).roundToInt().coerceAtLeast(1),
                true
            )
        } else src

        // Đặt ảnh lên nền trắng trước khi nhận diện để phần PNG trong suốt không bị hiểu thành màu đen.
        val flat = Bitmap.createBitmap(small.width, small.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(flat)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(small, 0f, 0f, null)

        val options = SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build()
        val segmenter = SubjectSegmentation.getClient(options)
        return try {
            val out = Tasks.await(
                segmenter.process(InputImage.fromBitmap(flat, 0)),
                TIMEOUT_SEC, TimeUnit.SECONDS
            )
            val buf = out.foregroundConfidenceMask
            if (buf == null) {
                lastError = "Không có mặt nạ"
                null
            } else {
                val n = flat.width * flat.height
                val arr = FloatArray(n)
                buf.rewind()
                buf.get(arr, 0, min(n, buf.remaining()))
                lastError = null
                Result(key, flat.width, flat.height, arr)
            }
        } catch (e: Exception) {
            lastError = e.message ?: e.javaClass.simpleName
            null
        } finally {
            segmenter.close()
        }
    }

    /**
     * Độ tin cậy chủ thể (0..1) trên lưới gw × gh, khớp đúng cách ImagePlanner đặt ảnh vào khung.
     * Mã hoá mặt nạ thành ảnh xám sao cho phần giấy đệm của fitScale luôn đọc ra là nền.
     */
    fun gridMask(src: Bitmap, gw: Int, gh: Int, fit: Int, darkPaper: Boolean): FloatArray? {
        val res = get(src) ?: return null
        val px = IntArray(res.w * res.h) { i ->
            val c = res.conf[i].coerceIn(0f, 1f)
            val v = ((if (darkPaper) c else 1f - c) * 255f).roundToInt().coerceIn(0, 255)
            Color.rgb(v, v, v)
        }
        val mb = Bitmap.createBitmap(res.w, res.h, Bitmap.Config.ARGB_8888)
        mb.setPixels(px, 0, res.w, 0, 0, res.w, res.h)
        val g = ImageFilters.fitScale(mb, gw, gh, fit, darkPaper)
        val gp = IntArray(gw * gh)
        g.getPixels(gp, 0, gw, 0, 0, gw, gh)
        return FloatArray(gw * gh) { i ->
            val v = Color.green(gp[i]) / 255f
            if (darkPaper) v else 1f - v
        }
    }

    /**
     * Áp mặt nạ lên r, g, b tại chỗ. SIMPLIFY: làm mờ nền để gộp thành ít màu, ít nét.
     * REMOVE: coi nền là giấy (không vẽ). Nền tím và PNG trong suốt chỉ được bỏ khi người dùng bật
     * ô vuông màu tím (ImagePlanner.skipPaper); mặt nạ AI bỏ thêm phần nền nó nhận ra. Trả về mặt nạ các ô không được dò viền (nền + giấy).
     */
    fun apply(
        m: FloatArray,
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        mode: Int,
        darkPaper: Boolean,
        paperPx: BooleanArray
    ): BooleanArray {
        val n = w * h
        if (mode == REMOVE) {
            for (i in 0 until n) {
                if (m[i] < 0.5f) {
                    if (darkPaper) {
                        r[i] = 0f; g[i] = 0f; b[i] = 0f
                    } else {
                        paperPx[i] = true
                    }
                }
            }
        } else if (mode == SIMPLIFY) {
            val rad = max(3, w / 50)
            for (a in arrayOf(r, g, b)) {
                val bl = ImageAnalyzer.boxBlur(ImageAnalyzer.boxBlur(a, w, h, rad), w, h, rad)
                for (i in 0 until n) {
                    if (!paperPx[i]) a[i] += (bl[i] - a[i]) * (1f - m[i]) * 0.9f
                }
            }
        }
        return BooleanArray(n) { paperPx[it] || m[it] < 0.35f }
    }
}
