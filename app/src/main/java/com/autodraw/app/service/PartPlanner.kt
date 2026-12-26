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
 *
 * Mỗi phần chỉ được xử lý khi tới lượt (không dựng sẵn cả 16 phần) để không tràn bộ nhớ.
 */
object PartPlanner {

    class Session(
        private val bmp: Bitmap,
        private val cal: Calibration,
        private val w: Int,
        private val h: Int,
        private val canvas: RectF,
        private val detail: Int,
        private val fit: Int,
        private val gridRows: Int,
        private val auto: Boolean,
        private val brushMax: Int,
        parts: Int,
        private val maxQuality: Boolean,
        private val maxRamMb: Int = 512,
        private val ultraRowsAllowed: Boolean = false,
        private val mergeColors: Boolean = true
    ) {
        val cols: Int
        val rows: Int
        val count: Int
        private val dark: Boolean
        /** Vùng vẽ thật: khung nhỏ lại theo đúng tỉ lệ ảnh (ảnh dài, ảnh ngang đều nằm trọn, không vẽ phần lề). */
        private val area: RectF
        private val aspect: Float
        private val areaRows: Int
        private val state = FloatArray(4) // H, S, V đang đặt trong HiPaint và số thứ tự loại bút đang chọn (0 = bút thứ 1), nối tiếp giữa các phần

        init {
            val lay = ImagePlanner.layout(parts, bmp.width.toFloat() / bmp.height)
            cols = lay.first
            rows = lay.second
            count = cols * rows
            // Tỉ lệ của MỘT phần ảnh sẽ được vẽ trong khung.
            val tileAspect = (bmp.width.toFloat() / cols) / (bmp.height.toFloat() / rows)
            val aw = min(canvas.width(), canvas.height() * tileAspect)
            val ah = aw / tileAspect
            val left = canvas.centerX() - aw / 2f
            val top = canvas.centerY() - ah / 2f
            area = RectF(left, top, left + aw, top + ah)
            aspect = aw / ah
            // Giữ cỡ ô lưới như cũ khi khung bị thấp lại (ảnh ngang). 0 = tự tính theo độ chi tiết.
            areaRows = if (gridRows > 0) (gridRows * ah / canvas.height()).toInt().coerceAtLeast(8) else 0
            dark = ImagePlanner.isDarkBackground(bmp) // quyết định chung cho cả ảnh để các phần đồng nhất
        }

        /** Chỉ gom màu phần [i] (để xem trước), không dựng bước vẽ. */
        fun planOnly(i: Int): ImagePlanner.Plan {
            val tile = ImagePlanner.crop(bmp, cols, rows, i)
            return ImagePlanner.plan(
                tile, aspect, detail, areaRows, fit, dark, maxQuality, maxRamMb,
                ultraRows = ultraRowsAllowed, mergeColors = mergeColors
            )
        }

        /**
         * Bước vẽ của phần [i]. Phải gọi lần lượt i = 0, 1, 2… vì màu H/S/V nối tiếp từ phần trước.
         * Phần không phải cuối kết thúc bằng [Step.Load] để runner xin phần kế tiếp khi tới lượt.
         */
        fun stepsFor(i: Int): Pair<ImagePlanner.Plan, List<Step>> {
            val base = planOnly(i)
            // Nhiều phần: đánh số 1, 2, 3… bằng bút ở góc để tự ghép thủ công đúng thứ tự.
            val plan = if (count > 1) ImagePlanner.withNumber(base, i + 1) else base
            val steps = ArrayList<Step>()
            if (i > 0) steps.addAll(newFrameSteps(i))
            steps.add(Step.Part(i))
            steps.addAll(DrawPlan.toSteps(plan, cal, w, h, area, auto, brushMax, state, verify = true))
            if (i + 1 < count) steps.add(Step.Load(i + 1))
            return plan to steps
        }

        /** Thời gian thêm khung hình giữa hai phần (ms), để cộng vào ước tính. */
        fun frameOverheadMs(): Long = (count - 1) * 2700L

        /**
         * Bấm "+" ở thanh khung hình để thêm khung mới (đang có [existing] khung). Các chip cách đều nhau;
         * nút "+" nằm ngay sau chip cuối và dừng ở mép phải khi thanh đầy (cuộn ngang).
         */
        private fun newFrameSteps(existing: Int): List<Step> {
            val a = cal.point(Target.LAYER_CHIP_1)
            val b = cal.point(Target.LAYER_CHIP_2)
            val x = min(a.x + (b.x - a.x) * existing, 608f / REF_W) * w
            return listOf(Step.Wait(600), Step.Tap(x, a.y * h), Step.Wait(1500))
        }
    }
}
