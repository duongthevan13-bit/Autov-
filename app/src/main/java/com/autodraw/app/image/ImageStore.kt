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
    private const val MAX_SIDE = 1600

    /** Giá trị tối đa của thanh Progressive (độ phân giải theo số hàng, kiểu 8640p). */
    const val MAX_PROGRESSIVE = 8640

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
            File(ctx.filesDir, FILE).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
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

    /** 0 = Thô, 1 = Vừa, 2 = Mịn. */
    fun detail(ctx: Context): Int = prefs(ctx).getInt("detail", 1).coerceIn(0, 2)

    fun setDetail(ctx: Context, d: Int) {
        prefs(ctx).edit().putInt("detail", d.coerceIn(0, 2)).apply()
    }

    /** Progressive: số hàng ngang của lưới vẽ (độ phân giải dọc), 0 = tự động theo Độ chi tiết. */
    fun progressive(ctx: Context): Int = prefs(ctx).getInt("progressive", 0).coerceIn(0, MAX_PROGRESSIVE)

    fun setProgressive(ctx: Context, n: Int) {
        prefs(ctx).edit().putInt("progressive", n.coerceIn(0, MAX_PROGRESSIVE)).apply()
    }
}
