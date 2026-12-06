package com.autodraw.app.overlay

import android.graphics.Bitmap
import android.graphics.Color

/**
 * (Tệp này trước đây chứa cửa sổ "Xem" và lớp "Bóng"; cả hai đã được gộp vào nút "Khung".)
 * Còn lại tiện ích làm "bóng": ảnh xem trước với phần giấy trong suốt.
 */
object GhostImage {
    /** Màu giấy dùng trong ImagePlanner.plan khi dựng ảnh xem trước. */
    private val PAPER = 0xFFF2F2F2.toInt()
    private val PAPER_DARK = 0xFF010101.toInt()

    fun fromPreview(src: Bitmap): Bitmap? {
        val ghost = src.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val w = ghost.width
        val h = ghost.height
        val px = IntArray(w * h)
        ghost.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) if (px[i] == PAPER || px[i] == PAPER_DARK) px[i] = Color.TRANSPARENT
        ghost.setPixels(px, 0, w, 0, 0, w, h)
        return ghost
    }
}
