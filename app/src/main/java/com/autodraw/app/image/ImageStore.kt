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

    /** MAX đã bỏ cơ chế chia ảnh thành nhiều mảnh; luôn xử lý toàn ảnh. */
    fun parts(ctx: Context): Int = 1
}
                }
            }
        }

        if (hq) {
            ImageFilters.sharpen(r, g, b, gw, gh, 0.5f)
            for (i in 0 until n) {
                lum[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            }
        }

        val f0: FloatArray
        val f1: FloatArray
        val f2: FloatArray

        if (hq) {
            f0 = FloatArray(n)
            f1 = FloatArray(n)
            f2 = FloatArray(n)
            ImageFilters.toLab(r, g, b, f0, f1, f2)
        } else {
            f0 = r
            f1 = g
            f2 = b
        }

        val stepS = maxOf(1, n / 250_000)
        var sample = (0 until n step stepS)
            .filter { !paperPx[it] }
            .sortedBy { lum[it] }

        if (sample.isEmpty()) sample = listOf(0)

        val sn = sample.size
        val c0 = FloatArray(k)
        val c1 = FloatArray(k)
        val c2 = FloatArray(k)

        if (hq) {
            val first = sample[sn / 2]
            c0[0] = f0[first]
            c1[0] = f1[first]
            c2[0] = f2[first]

            val md = FloatArray(sn)

            for (j in 0 until sn) {
                val i = sample[j]
                val d0 = f0[i] - c0[0]
                val d1 = f1[i] - c1[0]
                val d2 = f2[i] - c2[0]
                md[j] = d0 * d0 + d1 * d1 + d2 * d2
            }

            for (c in 1 until k) {
                var bj = 0
                for (j in 1 until sn) {
                    if (md[j] > md[bj]) bj = j
                }

                val i = sample[bj]
                c0[c] = f0[i]
                c1[c] = f1[i]
                c2[c] = f2[i]

                for (j in 0 until sn) {
                    val q = sample[j]
                    val d0 = f0[q] - c0[c]
                    val d1 = f1[q] - c1[c]
                    val d2 = f2[q] - c2[c]
                    val dd = d0 * d0 + d1 * d1 + d2 * d2
                    if (dd < md[j]) md[j] = dd
                }
            }
        } else {
            for (c in 0 until k) {
                val idx = sample[(((c + 0.5f) / k) * sn).toInt().coerceIn(0, sn - 1)]
                c0[c] = f0[idx]
                c1[c] = f1[idx]
                c2[c] = f2[idx]
            }
        }

        val label = IntArray(n)

        fun assignOne(i: Int) {
            var best = 0
            var bd = Float.MAX_VALUE

            for (c in 0 until k) {
                val d0 = f0[i] - c0[c]
                val d1 = f1[i] - c1[c]
                val d2 = f2[i] - c2[c]
                val dd = d0 * d0 + d1 * d1 + d2 * d2

                if (dd < bd) {
                    bd = dd
                    best = c
                }
            }

            label[i] = best
        }

        for (iter in 0 until 60) {
            for (i in sample) assignOne(i)

            val s0 = FloatArray(k)
            val s1 = FloatArray(k)
            val s2 = FloatArray(k)
            val cnt = IntArray(k)

            for (i in sample) {
                val c = label[i]
                s0[c] += f0[i]
                s1[c] += f1[i]
                s2[c] += f2[i]
                cnt[c]++
            }

            var moved = 0f

            for (c in 0 until k) {
                if (cnt[c] > 0) {
                    val n0 = s0[c] / cnt[c]
                    val n1 = s1[c] / cnt[c]
                    val n2 = s2[c] / cnt[c]

                    moved += abs(n0 - c0[c]) +
                        abs(n1 - c1[c]) +
                        abs(n2 - c2[c])

                    c0[c] = n0
                    c1[c] = n1
                    c2[c] = n2
                }
            }

            if (moved < 0.02f * k) break
        }

        for (i in 0 until n) {
            if (paperPx[i]) label[i] = k else assignOne(i)
        }

        val cr = FloatArray(k)
        val cg = FloatArray(k)
        val cb = FloatArray(k)

        run {
            val cnt = IntArray(k)

            for (i in 0 until n) {
                val c = label[i]
                if (c == k) continue
                cr[c] += r[i]
                cg[c] += g[i]
                cb[c] += b[i]
                cnt[c]++
            }

            for (c in 0 until k) {
                if (cnt[c] > 0) {
                    val invCount = 1f / cnt[c].toFloat()
                    cr[c] *= invCount
                    cg[c] *= invCount
                    cb[c] *= invCount
                }
            }
        }

        ImageFilters.removeSpecks(
            label, gw, gh, k,
            maxOf(2, gw / 300),
            c0, c1, c2
        )

        val smooth = label
        val hsv = FloatArray(3)
        val count = IntArray(k + 1)

        for (i in 0 until n) count[smooth[i]]++

        class Cluster(
            val id: Int,
            val rgb: Int,
            val h: Float,
            val s: Float,
            val v: Float,
            val lum: Float,
            val paper: Boolean
        )

        val clusters = (0..k).filter { count[it] > 0 }.map { c ->
            if (c == k) {
                Cluster(k, PAPER_PURPLE, 285f, 0.016f, 0.99f, 250f, true)
            } else {
                val rgb = Color.rgb(
                    cr[c].roundToInt().coerceIn(0, 255),
                    cg[c].roundToInt().coerceIn(0, 255),
                    cb[c].roundToInt().coerceIn(0, 255)
                )

                Color.colorToHSV(rgb, hsv)

                val l = 0.299f * cr[c] + 0.587f * cg[c] + 0.114f * cb[c]

                Cluster(
                    c, rgb, hsv[0], hsv[1], hsv[2], l,
                    if (darkPaper) hsv[2] <= 0.12f
                    else isPaperPurple(hsv[0], hsv[1], hsv[2])
                )
            }
        }

        val drawn = clusters.filter { !it.paper }.sortedByDescending { it.lum }
        val order = IntArray(k + 1) { -1 }

        for (j in drawn.indices) order[drawn[j].id] = j

        val layerSegs = Array(drawn.size) { ArrayList<Seg>() }

        for (y in 0 until gh) {
            val base = y * gw

            for (j in drawn.indices) {
                var x = 0

                while (x < gw) {
                    if (order[smooth[base + x]] >= j) {
                        var e = x

                        while (e + 1 < gw && order[smooth[base + e + 1]] >= j) e++

                        layerSegs[j].add(Seg(y, x, e))
                        x = e + 1
                    } else x++
                }
            }
        }

        val planned = drawn.mapIndexed { j, cl ->
            PlannedColor(cl.rgb, cl.h, cl.s, cl.v, layerSegs[j])
        }

        val paperById = clusters.associate { it.id to it.paper }
        val rgbById = clusters.associate { it.id to it.rgb }
        val small = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        val paperCol = if (darkPaper) 0xFF010101.toInt() else 0xFFF2F2F2.toInt()
        val outPx = IntArray(n)

        for (i in 0 until n) {
            val id = smooth[i]
            outPx[i] = if (paperById[id] == true) paperCol
            else (rgbById[id] ?: Color.WHITE)
        }

        small.setPixels(outPx, 0, gw, 0, 0, gw, gh)

        val scale = (480 / gw).coerceAtLeast(1)
        val preview = Bitmap.createScaledBitmap(
            small,
            gw * scale,
            gh * scale,
            false
        )

        return Plan(gw, gh, planned, preview)
    }

    const val MAX_ROWS = 1800
    const val ULTRA_MAX_ROWS = 2500
    const val MAX_RAM_FOR_ULTRA_ROWS_MB = 200 * 1024

    /**
     * Máy có ngân sách RAM MAX lớn hơn 200 GB mới được bỏ giới hạn 1800 lên 2500 hàng.
     * Vẫn giữ giới hạn theo chiều cao canvas để không tạo nét nhỏ hơn khả năng hiển thị.
     */
    fun effectiveRows(
        progressive: Int,
        canvasHeightPx: Float,
        maxQuality: Boolean = false,
        maxRamMb: Int = 64
    ): Int {
        if (progressive <= 0) return 0
        val rowLimit = if (maxQuality && maxRamMb > MAX_RAM_FOR_ULTRA_ROWS_MB) ULTRA_MAX_ROWS else MAX_ROWS
        val canvasLimit = canvasHeightPx.toInt().coerceAtLeast(8)
        return minOf(progressive, rowLimit, canvasLimit).coerceAtLeast(8)
    }

    fun isDarkBackground(src: Bitmap): Boolean =
        ImageFilters.hasDarkBorder(src)
}
