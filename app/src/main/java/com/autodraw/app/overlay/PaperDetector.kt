package com.autodraw.app.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF

/** Tìm mép tờ giấy TRỐNG (sáng) trên nền tối của HiPaint, bắt đầu từ giữa khung đang lưu. */
object PaperDetector {
    private const val DARK = 70

    /** [start] và kết quả là pixel màn hình; null nếu không tìm được mép rõ ràng. */
    fun find(bmp: Bitmap, start: RectF): RectF? {
        val cx = start.centerX().toInt().coerceIn(0, bmp.width - 1)
        val cy = start.centerY().toInt().coerceIn(0, bmp.height - 1)
        fun dark(x: Int, y: Int): Boolean {
            val c = bmp.getPixel(x, y)
            return maxOf(Color.red(c), Color.green(c), Color.blue(c)) < DARK
        }
        if (dark(cx, cy)) return null
        // Đi từ (x, y) theo hướng (dx, dy) tới khi gặp nền tối; trả về toạ độ mép.
        fun walk(x: Int, y: Int, dx: Int, dy: Int): Int {
            var px = x
            var py = y
            while (px + dx in 0 until bmp.width && py + dy in 0 until bmp.height && !dark(px + dx, py + dy)) {
                px += dx
                py += dy
            }
            return if (dx != 0) px else py
        }
        // Đo trên 9 đường rồi lấy trung vị, để một đường bị bảng nổi che không làm sai.
        fun median(values: List<Int>) = values.sorted()[values.size / 2]
        val ys = (1..9).map { (cy + (it - 5) * start.height() / 12).toInt().coerceIn(0, bmp.height - 1) }
            .filter { !dark(cx, it) }
        val xs = (1..9).map { (cx + (it - 5) * start.width() / 12).toInt().coerceIn(0, bmp.width - 1) }
            .filter { !dark(it, cy) }
        if (ys.size < 5 || xs.size < 5) return null
        val left = median(ys.map { walk(cx, it, -1, 0) })
        val right = median(ys.map { walk(cx, it, 1, 0) }) + 1
        val top = median(xs.map { walk(it, cy, 0, -1) })
        val bottom = median(xs.map { walk(it, cy, 0, 1) }) + 1
        val r = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        if (r.width() < bmp.width * 0.3f || r.height() < bmp.width * 0.3f) return null
        // Chạm mép trên/dưới màn hình nghĩa là không thấy nền tối: không tin kết quả.
        if (top <= 0 || bottom >= bmp.height) return null
        return r
    }
}
