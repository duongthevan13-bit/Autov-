package com.autodraw.app.service

import android.graphics.Bitmap
import android.graphics.RectF
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.REF_W
import com.autodraw.app.config.Target
import com.autodraw.app.image.ImagePlanner
import kotlin.math.min

/**
 * Chia ảnh thành nhiều phần; mỗi phần được vẽ đầy khung canvas trên MỘT KHUNG HÌNH riêng của HiPaint
 * (thanh dưới cùng). Giữa hai phần, app bấm nút "+" ở thanh khung hình để thêm khung mới rồi vẽ tiếp.
 */
object PartPlanner {

    class Result(
        val plans: List<ImagePlanner.Plan>,
        val steps: List<Step>,
        val cols: Int,
        val rows: Int
    )

    fun build(
        bmp: Bitmap,
        cal: Calibration,
        w: Int,
        h: Int,
        canvas: RectF,
        detail: Int,
        fit: Int,
        gridRows: Int,
        auto: Boolean,
        brushMax: Int,
        parts: Int,
        maxQuality: Boolean = false
    ): Result {
        val aspect = canvas.width() / canvas.height()
        val (cols, rows) = ImagePlanner.layout(parts, bmp.width.toFloat() / bmp.height)
        val count = cols * rows
        val dark = ImagePlanner.isDarkBackground(bmp) // quyết định chung cho cả ảnh để các phần đồng nhất
        val state = FloatArray(3)
        val plans = ArrayList<ImagePlanner.Plan>()
        val steps = ArrayList<Step>()
        for (i in 0 until count) {
            val tile = ImagePlanner.crop(bmp, cols, rows, i)
            val plan = ImagePlanner.plan(tile, aspect, detail, gridRows, fit, dark, maxQuality)
            plans.add(plan)
            if (i > 0) steps.addAll(newFrameSteps(cal, w, h, i))
            steps.add(Step.Part(i))
            steps.addAll(DrawPlan.toSteps(plan, cal, w, h, canvas, auto, brushMax, state))
        }
        return Result(plans, steps, cols, rows)
    }

    /**
     * Bấm "+" ở thanh khung hình để thêm khung mới (đang có [existing] khung). Các chip cách đều nhau;
     * nút "+" nằm ngay sau chip cuối và dừng ở mép phải khi thanh đầy (cuộn ngang).
     */
    private fun newFrameSteps(cal: Calibration, w: Int, h: Int, existing: Int): List<Step> {
        val a = cal.point(Target.LAYER_CHIP_1)
        val b = cal.point(Target.LAYER_CHIP_2)
        val x = min(a.x + (b.x - a.x) * existing, 608f / REF_W) * w
        return listOf(Step.Wait(600), Step.Tap(x, a.y * h), Step.Wait(1500))
    }
}
