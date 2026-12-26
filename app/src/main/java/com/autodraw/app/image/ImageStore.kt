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

    /** Progressive tối đa ở chế độ thường và MAX. */
    const val NORMAL_MAX_PROGRESSIVE = 1200
    const val MAX_QUALITY_PROGRESSIVE = 2500
    const val MAX_RAM_FOR_2500_MB = 200 * 1024

    fun save(ctx: Context, uri: Uri, name: String = FILE): Boolean = try {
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
            val format = if (name.endsWith(".png")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            File(ctx.filesDir, name).outputStream().use { out.compress(format, 100, it) }
            true
        }
    } catch (e: Exception) {
        false
    }

    /** Đọc ảnh đã chọn và áp bộ lọc đang chọn (đồng nhất cho xem trước và ảnh dùng để vẽ). */
    /** Ảnh riêng của từng bộ phận (PNG để giữ nền trong suốt). */
    fun partName(kind: String, i: Int) = "part_${kind}_$i.png"
    fun has(ctx: Context, name: String) = File(ctx.filesDir, name).exists()
    fun delete(ctx: Context, name: String) { File(ctx.filesDir, name).delete() }

    fun load(ctx: Context, name: String = FILE): Bitmap? {
        val f = File(ctx.filesDir, name)
        if (!f.exists()) return null
        val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
        return ImageFilters.applyPreset(bmp, filterMode(ctx))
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

    /** Mức tối đa của thanh Progressive: MAX mở thanh tới 2500p. */
    fun maxProgressive(ctx: Context): Int =
        if (maxQuality(ctx)) MAX_QUALITY_PROGRESSIVE else NORMAL_MAX_PROGRESSIVE

    /** Progressive: số hàng của lưới vẽ; 0 = tự động theo Độ chi tiết. */
    fun progressive(ctx: Context): Int =
        prefs(ctx).getInt("progressive", 0).coerceIn(0, maxProgressive(ctx))

    fun setProgressive(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("progressive", n.coerceIn(0, MAX_QUALITY_PROGRESSIVE)).apply()
    }

    /** 0 = ảnh thường; 1 = Áo; 2 = Quần; 3 = Đầu (vẽ lần lượt trên các tab bộ phận của HiPaint). */
    fun bodyMode(ctx: Context): Int = prefs(ctx).getInt("body_mode", 0).coerceIn(0, 3)

    fun setBodyMode(ctx: Context, m: Int) {
        prefs(ctx).edit().putInt("body_mode", m.coerceIn(0, 3)).apply()
    }

    /** Chế độ MAX: mặc định tắt để giữ tốc độ và cách xử lý thông thường. */
    fun maxQuality(ctx: Context): Boolean = prefs(ctx).getBoolean("max_quality", false)

    fun setMaxQuality(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("max_quality", enabled).apply()
    }

    /**
     * Gộp màu gần nhau: bật (mặc định) thì các cụm màu gần giống nhau được gộp làm một, ảnh gọn
     * và sạch hơn, vẽ nhanh hơn. Tắt thì giữ riêng từng cụm màu và tăng số màu lên, vẽ sát ảnh
     * gốc hơn nhưng nhiều màu hơn nên vẽ lâu hơn nhiều.
     */
    fun mergeColors(ctx: Context): Boolean = prefs(ctx).getBoolean("merge_colors", true)

    fun setMergeColors(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("merge_colors", enabled).apply()
    }

    /**
     * Các mức RAM cho MAX. Giới hạn ở khoảng 25% heap tối đa của ứng dụng để chừa bộ nhớ
     * cho Android, ảnh nguồn, giao diện và các thành phần khác.
     */
    fun availableRamChoices(ctx: Context): List<Int> {
        // Đây là heap tối đa mà tiến trình ứng dụng được phép dùng, không phải RAM ảo.
        // Chừa 45% heap cho ảnh nguồn, bitmap tạm, giao diện và hệ điều hành.
        val heapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val safeMax = (heapMb * 0.55).toLong().coerceAtLeast(16L)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val steps = listOf(
            16, 24, 32, 48, 64, 96, 128, 192, 256, 384, 512, 768,
            1024, 1536, 2048, 4096, 8192, 16384, 32768, 65536,
            131072, 204800, 262144
        )
        val choices = steps.filter { it <= safeMax }
        return choices.ifEmpty { listOf(safeMax) }
    }

    /** Mức RAM MAX đang chọn; tự điều chỉnh nếu thiết bị/heap thay đổi. */
    fun maxRamMb(ctx: Context): Int {
        val choices = availableRamChoices(ctx)
        val saved = prefs(ctx).getInt("max_ram_mb", choices.last())
        return choices.lastOrNull { it <= saved } ?: choices.first()
    }

    fun setMaxRamMb(ctx: Context, mb: Int) {
        val choices = availableRamChoices(ctx)
        val safe = choices.lastOrNull { it <= mb } ?: choices.first()
        prefs(ctx).edit().putInt("max_ram_mb", safe).apply()
    }

    /** Ô vuông trên màn hình chính: bật thì nền tím #FCF9FD và PNG trong suốt được bỏ (không vẽ). */
    fun paperSkip(ctx: Context): Boolean = prefs(ctx).getBoolean("paper_skip", false)

    fun setPaperSkip(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("paper_skip", on).apply()
        ImagePlanner.skipPaper = on
    }

    /** Vẽ viền đen trên một lớp mới của HiPaint. */
    fun lineLayer(ctx: Context): Boolean = prefs(ctx).getBoolean("line_layer", false)

    fun setLineLayer(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("line_layer", on).apply()

    /** Hệ số tốc độ dùng để ước tính thời gian. */
    fun estimateSpeed(ctx: Context): Int = if (useShizuku(ctx)) shizukuSpeed(ctx) else 1

    fun inset(ctx: Context): Int = prefs(ctx).getInt("inset", 1).coerceIn(0, 6)

    fun setInset(ctx: Context, n: Int) = prefs(ctx).edit().putInt("inset", n).apply()

    fun rowStep(ctx: Context): Int = prefs(ctx).getInt("row_step", 2).coerceIn(1, 3)

    fun setRowStep(ctx: Context, n: Int) = prefs(ctx).edit().putInt("row_step", n).apply()

    fun artist(ctx: Context): Boolean = prefs(ctx).getBoolean("artist", false)

    fun setArtist(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("artist", on).apply()

    /** Gửi nét vẽ qua Shizuku thay cho cử chỉ Trợ năng. */
    fun useShizuku(ctx: Context): Boolean = prefs(ctx).getBoolean("use_shizuku", false)

    fun setUseShizuku(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("use_shizuku", on).apply()

    /** Hệ số tăng tốc nét vẽ khi dùng Shizuku: 1, 2 hoặc 3. */
    fun shizukuSpeed(ctx: Context): Int = prefs(ctx).getInt("shizuku_speed", 1).coerceIn(1, 3)

    fun setShizukuSpeed(ctx: Context, n: Int) = prefs(ctx).edit().putInt("shizuku_speed", n).apply()

    fun pixelGrid(ctx: Context): Int = if (prefs(ctx).getInt("pixel_grid", 0) > 0) 200 else 0

    fun setPixelGrid(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("pixel_grid", n).apply()
        ImagePlanner.pixelGrid = n
    }

    /** Mức phân tích ảnh: 0 tắt, 1 làm rõ ảnh, 2 làm rõ + viền nét (mặc định). */
    fun smart(ctx: Context): Int = prefs(ctx).getInt("smart_level", ImageAnalyzer.ENHANCE_OUTLINE).coerceIn(0, 2)

    fun setSmart(ctx: Context, level: Int) {
        val v = level.coerceIn(0, 2)
        prefs(ctx).edit().putInt("smart_level", v).apply()
        ImageAnalyzer.level = v
    }

    /** Tách chủ thể (ML Kit): 0 tắt, 1 đơn giản hoá nền, 2 bỏ nền. */
    fun subject(ctx: Context): Int = prefs(ctx).getInt("subject_mode", SubjectMask.SIMPLIFY).coerceIn(0, 2)

    fun setSubject(ctx: Context, mode: Int) {
        val v = mode.coerceIn(0, 2)
        prefs(ctx).edit().putInt("subject_mode", v).apply()
        SubjectMask.mode = v
    }

    /** Bộ lọc ảnh: 0 = ảnh gốc, còn lại theo ImageFilters.PRESET_NAMES. */
    fun filterMode(ctx: Context): Int =
        prefs(ctx).getInt("filter_mode", 0).coerceIn(0, ImageFilters.PRESET_NAMES.size - 1)

    fun setFilterMode(ctx: Context, mode: Int) {
        prefs(ctx).edit().putInt("filter_mode", mode.coerceIn(0, ImageFilters.PRESET_NAMES.size - 1)).apply()
    }

    /** RAM vật lý của máy (MB); 0 nếu không đọc được. */
    fun physicalRamMb(ctx: Context): Long {
        val am = ctx.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            ?: return 0L
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem / (1024L * 1024L)
    }

    /** Ngân sách RAM thực dùng cho MAX: không vượt quá 65% heap còn trống. */
    fun effectiveRamBudgetMb(ctx: Context, requestedMb: Int): Int {
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val free = (rt.maxMemory() - used).coerceAtLeast(8L * 1024L * 1024L)
        val safe = (free * 0.65).toLong()
        val wanted = requestedMb.coerceAtLeast(16).toLong() * 1024L * 1024L
        return (minOf(wanted, safe) / (1024L * 1024L)).toInt().coerceAtLeast(8)
    }

    /** Chỉ cho phép 2500 hàng khi MAX bật và RAM đã chọn vượt ngưỡng. */
    fun canUse2500Rows(ctx: Context): Boolean =
        maxQuality(ctx) && maxRamMb(ctx) > MAX_RAM_FOR_2500_MB

    /** MAX đã bỏ cơ chế chia ảnh thành nhiều mảnh; luôn xử lý toàn ảnh. */
    fun parts(ctx: Context): Int = 1
}
    
