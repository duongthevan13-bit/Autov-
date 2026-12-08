package com.autodraw.app.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import kotlin.math.max

/** Lưu ảnh đã chọn (đã xoay đúng chiều, thu nhỏ) và cài đặt độ chi tiết. */
object ImageStore {
    private const val FILE = "picked.jpg"
    private const val MAX_SIDE = 4096

    /** Giá trị tối đa của thanh Progressive (độ phân giải theo số hàng, kiểu 8640p). */
    const val MAX_PROGRESSIVE = 1200

    fun save(ctx: Context, uri: Uri): Boolean = try {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (bmp == null) {
            false
        } else {
            val orientation = runCatching {
                cr.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                    )
                }
            }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
            val rot = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rot != 0f) {
                val m = Matrix().apply { postRotate(rot) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            val scale = MAX_SIDE.toFloat() / max(bmp.width, bmp.height)
            if (scale < 1f) {
                bmp = Bitmap.createScaledBitmap(
                    bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1), true
                )
            }
            val out: Bitmap = bmp
            File(ctx.filesDir, FILE).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            true
        }
    } catch (e: Exception) {
        false
    }

    fun load(ctx: Context): Bitmap? {
        val f = File(ctx.filesDir, FILE)
        return if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("draw_settings", Context.MODE_PRIVATE)

    /** Cố định: Mịn. */
    fun detail(ctx: Context): Int = 2

    /** Cố định: vẽ toàn bộ ảnh, giữ tỉ lệ. */
    fun fit(ctx: Context): Int = ImagePlanner.FIT_WHOLE

    /** Cố định: nét thủ công. */
    fun strokeAuto(ctx: Context): Boolean = false

    /** Cỡ cọ (px) khi kéo thanh cỡ cọ về đầu phải; dùng để quy đổi cỡ cọ cần thiết ra vị trí thanh trượt. */
    const val BRUSH_MAX_MIN = 20
    const val BRUSH_MAX_LIMIT = 2000
    fun brushMaxPx(ctx: Context): Int = prefs(ctx).getInt("brush_max_px", 100).coerceIn(BRUSH_MAX_MIN, BRUSH_MAX_LIMIT)

    fun setBrushMaxPx(ctx: Context, px: Int) {
        prefs(ctx).edit().putInt("brush_max_px", px.coerceIn(BRUSH_MAX_MIN, BRUSH_MAX_LIMIT)).apply()
    }

    /** Progressive: số hàng ngang của lưới vẽ (độ phân giải dọc), 0 = tự động theo Độ chi tiết. */
    fun progressive(ctx: Context): Int = prefs(ctx).getInt("progressive", 0).coerceIn(0, MAX_PROGRESSIVE)

    fun setProgressive(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("progressive", n.coerceIn(0, MAX_PROGRESSIVE)).apply()
    }

    /** 0 = ảnh thường; 1 = Áo; 2 = Quần; 3 = Đầu (vẽ lần lượt trên các tab bộ phận của HiPaint). */
    fun bodyMode(ctx: Context): Int = prefs(ctx).getInt("body_mode", 0).coerceIn(0, 3)

    fun setBodyMode(ctx: Context, m: Int) {
        prefs(ctx).edit().putInt("body_mode", m.coerceIn(0, 3)).apply()
    }

    /** Đã bỏ nút MAX: không còn chia ảnh thành nhiều mảnh. */
    fun parts(ctx: Context): Int = 1

    /** MAX tắt mặc định để giữ tốc độ và cách xử lý cơ bản của bản cũ. */
    fun maxQuality(ctx: Context): Boolean = prefs(ctx).getBoolean("max_quality", false)

    fun setMaxQuality(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("max_quality", enabled).apply()
    }

    /** Ngân sách xử lý MAX; luôn giới hạn theo heap tối đa thực tế của thiết bị. */
    fun maxRamMb(ctx: Context): Int {
        val heapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt()
        val safeMax = (heapMb * 0.55f).toInt().coerceAtLeast(128)
        val saved = prefs(ctx).getInt("max_ram_mb", 512)
        return saved.coerceIn(128, safeMax)
    }

    fun setMaxRamMb(ctx: Context, mb: Int) {
        val heapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt()
        val safeMax = (heapMb * 0.55f).toInt().coerceAtLeast(128)
        prefs(ctx).edit().putInt("max_ram_mb", mb.coerceIn(128, safeMax)).apply()
    }

    fun availableRamChoices(ctx: Context): List<Int> {
        val heapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt()
        val cap = (heapMb * 0.55f).toInt().coerceAtLeast(128)
        return listOf(128, 192, 256, 384, 512, 768, 1024, 1536, 2048)
            .filter { it <= cap }.ifEmpty { listOf(cap) }
    }

    /** Trần số hàng khi MAX dùng lưới chỉ định thủ công; giảm đỉnh bộ nhớ trên máy yếu. */
    fun maxRowsForMax(ctx: Context): Int = when {
        maxRamMb(ctx) < 256 -> 360
        maxRamMb(ctx) < 384 -> 480
        maxRamMb(ctx) < 512 -> 600
        maxRamMb(ctx) < 768 -> 760
        maxRamMb(ctx) < 1024 -> 900
        maxRamMb(ctx) < 1536 -> 1050
        else -> 1200
    }
}
