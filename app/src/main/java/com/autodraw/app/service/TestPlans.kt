package com.autodraw.app.service

import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Target

/** Các kịch bản thử để kiểm tra khung vẽ và toạ độ nút đã căn đúng chưa. */
object TestPlans {

    /** Vẽ viền + 2 đường chéo trong khung canvas (toạ độ px). */
    fun drawTest(canvas: RectF): List<Step> {
        val w = canvas.width()
        val h = canvas.height()
        fun p(fx: Float, fy: Float) = PointF(canvas.left + w * fx, canvas.top + h * fy)
        return listOf(
            Step.Stroke(listOf(p(.05f, .05f), p(.95f, .05f), p(.95f, .95f), p(.05f, .95f), p(.05f, .05f)), 2500),
            Step.Wait(300),
            Step.Stroke(listOf(p(.05f, .05f), p(.95f, .95f)), 1200),
            Step.Wait(300),
            Step.Stroke(listOf(p(.95f, .05f), p(.05f,
