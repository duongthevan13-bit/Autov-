package com.autodraw.app.service

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.REF_H
import com.autodraw.app.config.REF_W
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import java.io.File
import kotlin.math.abs

/** Video 3 giây → 3 khung hình (tốc độ khung 1): vẽ khung đầu, rồi nhân đôi và chỉ sửa chỗ khác. */
object VideoFrames {
    const val REQ = 1002
    const val COUNT = 3

    private fun file(ctx: Context, i: Int) = File(ctx.filesDir, "frame_$i.png")
    fun has(ctx: Context) = (0 until COUNT).all { file(ctx, it).exists() }
    fun clear(ctx: Context) = (0 until COUNT).forEach { file(ctx, it).delete() }

    /** Video dài hơn 3 giây thì cho kéo chọn đoạn. */
    fun choose(act: Activity, uri: Uri, done: (String) -> Unit) {
        val r = MediaMetadataRetriever()
        val length = try {
            r.setDataSource(act, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } catch (e: Exception) {
            0L
        }
        if (length <= 0L) {
            r.release()
            done("Không đọc được video.")
            return
        }
        fun frame(ms: Long): Bitmap? =
            r.getFrameAtTime(ms.coerceAtMost(length - 1) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)

        fun save(start: Long) {
            done("Đang cắt 3 khung hình…")
            Thread {
                clear(act)
                var ok = true
                for (i in 0 until COUNT) {
                    val bmp = frame(start + 500 + i * 1000)
                    if (bmp == null) { ok = false; break }
                    val k = minOf(1f, 1024f / maxOf(bmp.width, bmp.height))
                    val small = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
                    file(act, i).outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                if (!ok) clear(act)
                r.release()
                act.runOnUiThread {
                    done(if (ok) "Đã lấy 3 khung. Bấm \"Vẽ\" trên bảng nổi." else "Không cắt được video.")
                }
            }.start()
        }

        if (length <= 3000) {
            save(0)
            return
        }
        val image = ImageView(act).apply { adjustViewBounds = true; maxHeight = 700; setImageBitmap(frame(0)) }
        val label = TextView(act).apply { text = "Đoạn 0.0s → 3.0s" }
        var start = 0L
        val bar = SeekBar(act).apply {
            max = (length - 3000).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                    start = p.toLong()
                    label.text = "Đoạn %.1fs → %.1fs".format(p / 1000f, p / 1000f + 3)
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) { image.setImageBitmap(frame(start)) }
            })
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            addView(image); addView(label); addView(bar)
        }
        AlertDialog.Builder(act).setTitle("Chọn đoạn 3 giây").setView(box).setCancelable(false)
            .setPositiveButton("Dùng đoạn này") { _, _ -> save(start) }
            .setNegativeButton("Huỷ") { _, _ -> r.release() }
            .show()
    }

    fun steps(ctx: Context, cal: Calibration, w: Int, h: Int): List<Step> {
        val c = cal.canvas()
        val canvas = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        val rows = ImagePlanner.effectiveRows(ImageStore.progressive(ctx), canvas.height(), ImageStore.maxQuality(ctx))
        val state = FloatArray(4)
        val out = ArrayList<Step>()
        var drawn = IntArray(0) // màu đang có trên canvas theo từng ô, 0 = trống

        fun tap(x: Float, y: Float, wait: Long) {
            out.add(Step.Tap(x, y))
            out.add(Step.Wait(wait))
        }

        for (f in 0 until COUNT) {
            val src = ImageStore.load(ctx, "frame_$f.png") ?: error("Thiếu khung hình")
            val flat = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply { drawColor(ImagePlanner.PAPER_PURPLE); drawBitmap(src, 0f, 0f, null) }
            val plan = ImagePlanner.plan(
                flat, canvas.width() / canvas.height(), ImageStore.detail(ctx), rows, ImagePlanner.FIT_WHOLE,
                ImagePlanner.isDarkBackground(flat), ImageStore.maxQuality(ctx), ImageStore.maxRamMb(ctx), smart = 1,
                mergeColors = ImageStore.mergeColors(ctx)
            )
            val gw = plan.gridW
            val gh = plan.gridH
            val target = IntArray(gw * gh)
            for (col in plan.colors) for (s in col.segs) for (x in s.x0..s.x1) target[s.row * gw + x] = col.rgb

            if (f == 0) {
                out.addAll(DrawPlan.toSteps(plan, cal, w, h, canvas, false, ImageStore.brushMaxPx(ctx), state))
                drawn = target
                continue
            }

            // Nhân đôi khung trước: bấm khung đang chọn, rồi bấm nút sao chép trong menu nhỏ.
            val chip = cal.stepped(Target.LAYER_CHIP_1, Target.LAYER_CHIP_2, f - 1)
            tap(chip.x * w, chip.y * h, 900)
            tap(370f / REF_W * w, 1432f / REF_H * h, 1500)

            val changed = BooleanArray(gw * gh) { differs(drawn[it], target[it]) }
            fun runs(match: (Int) -> Boolean): List<ImagePlanner.Seg> {
                val list = ArrayList<ImagePlanner.Seg>()
                for (row in 0 until gh) {
                    var x = 0
                    while (x < gw) {
                        if (!match(row * gw + x)) { x++; continue }
                        var e = x
                        while (e + 1 < gw && match(row * gw + e + 1)) e++
                        list.add(ImagePlanner.Seg(row, x, e))
                        x = e + 1
                    }
                }
                return list
            }

            // Chỗ khung mới để trống thì tẩy.
            val erase = runs { changed[it] && target[it] == 0 }
            if (erase.isNotEmpty()) {
                val eraser = cal.point(Target.TOOL_ERASER)
                tap(eraser.x * w, eraser.y * h, 700)
                for (s in erase) {
                    val y = canvas.top + (s.row + 0.5f) * canvas.height() / gh
                    val a = canvas.left + (s.x0 + 0.5f) * canvas.width() / gw
                    val len = maxOf((s.x1 - s.x0) * canvas.width() / gw, 1f)
                    out.add(Step.Stroke(listOf(PointF(a, y), PointF(a + len, y)), (60 + len * 0.9f).toLong(), s, 0))
                }
                val pen = cal.point(Target.TOOL_PEN)
                tap(pen.x * w, pen.y * h, 700)
            }

            val colors = plan.colors.mapNotNull { col ->
                val segs = runs { changed[it] && target[it] == col.rgb }
                if (segs.isEmpty()) null else ImagePlanner.PlannedColor(col.rgb, col.h, col.s, col.v, segs)
            }
            val diff = ImagePlanner.Plan(gw, gh, colors, plan.preview)
            out.addAll(DrawPlan.toSteps(diff, cal, w, h, canvas, false, ImageStore.brushMaxPx(ctx), state))
            drawn = IntArray(gw * gh) { if (changed[it]) target[it] else drawn[it] }
        }
        return out
    }

    /** Màu lệch ít (do mỗi khung tự chọn bảng màu) coi như giống nhau. */
    private fun differs(a: Int, b: Int): Boolean {
        if (a == 0 || b == 0) return a != b
        fun d(shift: Int) = abs((a shr shift and 0xFF) - (b shr shift and 0xFF))
        return d(16) + d(8) + d(0) > 48
    }
}
