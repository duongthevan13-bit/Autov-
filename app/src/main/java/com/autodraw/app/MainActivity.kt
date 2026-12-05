package com.autodraw.app

import android.app.Activity
import android.content.Intent
import android.graphics.RectF
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Screen
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.service.AutoDrawService
import com.autodraw.app.service.DrawPlan
import com.autodraw.app.service.formatDuration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var info: TextView
    private lateinit var detailBtn: Button
    private lateinit var progLabel: TextView
    private var planVersion = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(24), px(20), px(24))
        }
        fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            text = s
            textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, px(6), 0, px(6))
        }
        fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        column.addView(text("AutoDraw", 26f, true))
        status = text("", 15f, true)
        column.addView(status)

        column.addView(btn("1. Bật dịch vụ trợ năng") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        column.addView(btn("2. Hiện bảng điều khiển nổi") {
            val overlay = AutoDrawService.instance?.overlay
            if (overlay == null) {
                Toast.makeText(this, "Hãy bật dịch vụ trợ năng AutoDraw trước", Toast.LENGTH_LONG).show()
            } else {
                overlay.show()
                moveTaskToBack(true)
            }
        })
        column.addView(btn("3. Chọn ảnh") {
            val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(Intent.createChooser(i, "Chọn ảnh"), REQ_IMAGE)
        })
        detailBtn = btn("") {
            ImageStore.setDetail(this, (ImageStore.detail(this) + 1) % 3)
            refreshPreview()
        }
        column.addView(detailBtn)

        progLabel = text("", 13f)
        column.addView(progLabel)
        column.addView(SeekBar(this).apply {
            max = ImageStore.MAX_PROGRESSIVE
            progress = ImageStore.progressive(this@MainActivity)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) {
                        ImageStore.setProgressive(this@MainActivity, value)
                        updateProgLabel()
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = refreshPreview()
            })
        })

        info = text("", 13f)
        column.addView(info)
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(340))
        }
        column.addView(preview)

        column.addView(btn("Đặt lại toạ độ về mặc định") {
            Calibration(this).reset()
            Toast.makeText(this, "Đã đặt lại toạ độ", Toast.LENGTH_SHORT).show()
            refreshPreview()
        })

        column.addView(
            text(
                "Cách dùng:\n" +
                    "• Bật dịch vụ AutoDraw trong Cài đặt trợ năng (không cần quyền \"hiển thị trên ứng dụng khác\").\n" +
                    "• Nếu Android chặn: Cài đặt → Ứng dụng → AutoDraw → ⋮ → \"Cho phép cài đặt bị hạn chế\", rồi bật lại.\n" +
                    "• Mở HiPaint, dùng bảng nổi: \"Khung\" căn vùng canvas, \"Căn nút\" kéo dấu + vào đúng nút, " +
                    "\"Vẽ thử\" / \"Thử nút\" để kiểm tra.\n" +
                    "• Chọn ảnh ở đây, xem trước bản gom màu, rồi bấm \"🎨 Vẽ ảnh\" trên bảng nổi.\n" +
                    "• Thanh Progressive (0–8640p): độ phân giải theo số hàng; càng cao càng nét nhưng càng lâu. 0 = tự động theo Độ chi tiết.\n" +
                    "• Bảng nổi hiện thời gian còn lại và giờ xong; Tạm dừng thì giờ dừng, Tiếp tục thì giờ chạy tiếp. Nút \"Thu gọn\" ẩn bớt nút.\n" +
                    "• Trước khi vẽ: chọn bút, màu đang là mặc định (H=S=V=0), cỡ cọ vừa bằng chiều cao một hàng " +
                    "(xem số px ở phần xem trước), canvas trống.\n" +
                    "• Đặt bảng nổi ở chỗ không che canvas (kéo bằng dòng chữ AutoDraw).",
                14f
            )
        )

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
        refreshPreview()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMAGE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        info.text = "Đang đọc ảnh…"
        val ctx = applicationContext
        Thread {
            val ok = ImageStore.save(ctx, uri)
            runOnUiThread {
                if (ok) refreshPreview() else info.text = "Không đọc được ảnh này."
            }
        }.start()
    }

    /** Xử lý ảnh đã chọn ở luồng nền và hiện bản gom màu + số nét + thời gian ước tính. */
    private fun refreshPreview() {
        detailBtn.text = "Độ chi tiết: ${ImagePlanner.DETAIL_NAMES[ImageStore.detail(this)]} (bấm để đổi)"
        updateProgLabel()
        val ctx = applicationContext
        val my = ++planVersion
        info.text = "Đang xử lý ảnh…"
        Thread {
            val bmp = ImageStore.load(ctx)
            if (bmp == null) {
                runOnUiThread {
                    if (my == planVersion) {
                        preview.setImageDrawable(null)
                        info.text = "Chưa chọn ảnh."
                    }
                }
            } else {
                val (w, h) = Screen.realSize(ctx)
                val cal = Calibration(ctx)
                val c = cal.canvas()
                val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
                val rows = ImagePlanner.effectiveRows(ImageStore.progressive(ctx), px.height())
                val plan = ImagePlanner.plan(bmp, px.width() / px.height(), ImageStore.detail(ctx), rows)
                val steps = DrawPlan.toSteps(plan, cal, w, h, px)
                val ms = DrawPlan.estimateMs(steps)
                val finish = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + ms))
                val rowPx = (px.height() / plan.gridH).toInt()
                val msg = "${plan.strokeCount} nét, ${plan.colors.size} màu, lưới ${plan.gridW}×${plan.gridH}\n" +
                    "⏱ Thời gian ước tính: ${formatDuration(ms)} (bấm vẽ ngay thì xong lúc $finish)\n" +
                    "Mỗi hàng cao ~$rowPx px. Vùng xám nhạt = giấy trắng, không vẽ."
                runOnUiThread {
                    if (my == planVersion) {
                        preview.setImageBitmap(plan.preview)
                        info.text = msg
                    }
                }
            }
        }.start()
    }

    /** Hiện giá trị Progressive đã chọn và số hàng thực tế sẽ dùng (bị chặn bởi canvas / bộ nhớ). */
    private fun updateProgLabel() {
        val lim = ImageStore.progressive(this)
        progLabel.text = if (lim == 0) {
            "Progressive: 0 (tự động theo Độ chi tiết)"
        } else {
            val (_, h) = Screen.realSize(this)
            val c = Calibration(this).canvas()
            val eff = ImagePlanner.effectiveRows(lim, (c.bottom - c.top) * h)
            "Progressive: ${lim}p → vẽ thực tế $eff hàng" + (if (eff < lim) " (đã chặn ở mức tối đa của canvas/máy)" else "")
        }
    }

    override fun onResume() {
        super.onResume()
        val on = AutoDrawService.instance != null
        status.text = if (on) "✅ Dịch vụ trợ năng: ĐANG BẬT" else "⚠️ Dịch vụ trợ năng: CHƯA BẬT"
    }

    private companion object {
        const val REQ_IMAGE = 1001
    }
}
