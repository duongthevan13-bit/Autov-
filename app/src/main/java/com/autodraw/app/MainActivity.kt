package com.autodraw.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.autodraw.app.config.Calibration
import com.autodraw.app.service.AutoDrawService

class MainActivity : Activity() {

    private lateinit var status: TextView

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
        column.addView(btn("Đặt lại toạ độ về mặc định") {
            Calibration(this).reset()
            Toast.makeText(this, "Đã đặt lại toạ độ", Toast.LENGTH_SHORT).show()
        })

        column.addView(
            text(
                "Cách dùng:\n" +
                    "• Bật dịch vụ AutoDraw trong Cài đặt trợ năng (không cần quyền \"hiển thị trên ứng dụng khác\").\n" +
                    "• Nếu Android chặn: Cài đặt → Ứng dụng → AutoDraw → ⋮ → \"Cho phép cài đặt bị hạn chế\", rồi bật lại.\n" +
                    "• Mở HiPaint, dùng bảng nổi: \"Khung\" để căn vùng canvas, \"Căn nút\" để kéo dấu + vào đúng nút, " +
                    "\"Vẽ thử\" / \"Thử nút\" để kiểm tra.\n" +
                    "• Đặt bảng nổi ở chỗ không che canvas (kéo bằng dòng chữ AutoDraw).",
                14f
            )
        )

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
    }

    override fun onResume() {
        super.onResume()
        val on = AutoDrawService.instance != null
        status.text = if (on) "✅ Dịch vụ trợ năng: ĐANG BẬT" else "⚠️ Dịch vụ trợ năng: CHƯA BẬT"
    }
}
