package com.autodraw.app

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Switch
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.net.Uri
import android.content.pm.PackageManager
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Screen
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.overlay.OverlayController
import com.autodraw.app.service.AutoDrawService
import com.autodraw.app.service.BodyKind
import com.autodraw.app.service.BodyPlanner
import com.autodraw.app.service.PartPlanner
import com.autodraw.app.service.DrawPlan
import com.autodraw.app.service.TestPlans

class MainActivity : Activity() {
    private val bg = Color.rgb(10, 15, 32)
    private val panel = Color.rgb(20, 29, 51)
    private val panel2 = Color.rgb(26, 37, 64)
    private val accent = Color.rgb(143, 105, 255)
    private val accent2 = Color.rgb(86, 209, 190)
    private val muted = Color.rgb(160, 171, 195)
    private val white = Color.rgb(240, 243, 255)

    private lateinit var root: LinearLayout
    private lateinit var maxSwitch: Switch
    private lateinit var ramLabel: TextView
    private lateinit var ramSpinner: Spinner
    private lateinit var ramBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(24))
            setBackgroundColor(bg)
        }

        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)

        root.addView(text("VẼ TRANH AUTU", 27, white, true).apply {
            setPadding(0, dp(8), 0, dp(4))
        })
        root.addView(text("Công cụ chuyển ảnh thành nét vẽ tự động", 14, muted))
        root.addView(space(18))

        val statusCard = card()
        statusCard.addView(text("TRẠNG THÁI DỊCH VỤ", 12, accent2, true))
        statusCard.addView(text(
            if (AutoDrawService.instance != null) "Đã kết nối dịch vụ vẽ"
            else "Chưa kết nối · Bật quyền Trợ năng",
            15, white
        ).apply { setPadding(0, dp(8), 0, 0) })
        statusCard.addView(actionButton("Mở cài đặt Trợ năng") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(statusCard)
        root.addView(space(14))

        val maxCard = card()
        maxCard.addView(text("CHẾ ĐỘ CHẤT LƯỢNG", 13, accent2, true))
        maxSwitch = Switch(this).apply {
            text = "MAX – chi tiết tối đa"
            textSize = 16f
            setTextColor(white)
            isChecked = ImageStore.maxQuality(this@MainActivity)
            buttonTintList = ColorStateList.valueOf(accent)
            setOnCheckedChangeListener { _, checked ->
                ImageStore.setMaxQuality(this@MainActivity, checked)
                ramBox.visibility = if (checked) View.VISIBLE else View.GONE
            }
        }
        maxCard.addView(maxSwitch)
        ramBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (ImageStore.maxQuality(this@MainActivity)) View.VISIBLE else View.GONE
            setPadding(0, dp(10), 0, 0)
        }
        ramLabel = text("Giới hạn RAM cho MAX", 14, white, true)
        ramBox.addView(ramLabel)
        ramSpinner = Spinner(this)
        val ramChoices = ImageStore.availableRamChoices(this)
        val ramAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item,
            ramChoices.map { "$it MB" }).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        ramSpinner.adapter = ramAdapter
        val currentRam = ImageStore.maxRamMb(this)
        ramSpinner.setSelection(ramChoices.indexOf(currentRam).coerceAtLeast(0))
        ramSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                ImageStore.setMaxRamMb(this@MainActivity, ramChoices[position])
            }
        }
        ramBox.addView(ramSpinner)
        maxCard.addView(ramBox)
        maxCard.addView(text(
            "MAX xử lý ảnh ở độ phân giải cao hơn và có thể mất nhiều thời gian hơn. " +
                "Chọn giới hạn RAM thấp nếu máy dễ bị thoát ứng dụng.",
            12, muted
        ).apply { setPadding(0, dp(8), 0, 0) })
        root.addView(maxCard)
        root.addView(space(14))

        val imageCard = card()
        imageCard.addView(text("ẢNH ĐẦU VÀO", 13, accent2, true))
        imageCard.addView(actionButton("Chọn ảnh") { pickImage() })
        imageCard.addView(actionButton("Xóa ảnh đã chọn") {
            deleteImage()
        })
        root.addView(imageCard)
        root.addView(space(14))

        val settingsCard = card()
        settingsCard.addView(text("CÀI ĐẶT VẼ", 13, accent2, true))
        settingsCard.addView(text("Số hàng chi tiết MAX (0 = tự động)", 13, white))
        val rowInput = android.widget.EditText(this).apply {
            setText(ImageStore.progressive(this@MainActivity).toString())
            setTextColor(white)
            setHintTextColor(muted)
            hint = "0"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(panel2, 10)
        }
        settingsCard.addView(rowInput)
        settingsCard.addView(actionButton("Lưu số hàng") {
            val n = rowInput.text.toString().toIntOrNull() ?: 0
            ImageStore.setProgressive(this@MainActivity, n)
            Toast.makeText(this, "Đã lưu", Toast.LENGTH_SHORT).show()
        })
        settingsCard.addView(text("Cỡ cọ tối đa (px)", 13, white))
        val brushInput = android.widget.EditText(this).apply {
            setText(ImageStore.brushMaxPx(this@MainActivity).toString())
            setTextColor(white)
            setHintTextColor(muted)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(panel2, 10)
        }
        settingsCard.addView(brushInput)
        settingsCard.addView(actionButton("Lưu cỡ cọ") {
            val n = brushInput.text.toString().toIntOrNull() ?: 100
            ImageStore.setBrushMaxPx(this@MainActivity, n)
            Toast.makeText(this, "Đã lưu", Toast.LENGTH_SHORT).show()
        })
        root.addView(settingsCard)
        root.addView(space(14))

        val calibrationCard = card()
        calibrationCard.addView(text("CĂN CHỈNH MÀN HÌNH", 13, accent2, true))
        calibrationCard.addView(actionButton("Căn chỉnh tọa độ") {
            startActivity(Intent(this, CalibrationActivity::class.java))
        })
        root.addView(calibrationCard)
        root.addView(space(14))

        val drawCard = card()
        drawCard.addView(text("BẮT ĐẦU VẼ", 13, accent2, true))
        drawCard.addView(actionButton("Vẽ ảnh đã chọn") { startDrawing() })
        drawCard.addView(actionButton("Vẽ thử hoa văn") { runTest() })
        root.addView(drawCard)
        root.addView(space(14))

        val bodyCard = card()
        bodyCard.addView(text("VẼ THEO BỘ PHẬN", 13, accent2, true))
        bodyCard.addView(actionButton("Vẽ áo") { startBodyDrawing(BodyKind.SHIRT) })
        bodyCard.addView(actionButton("Vẽ quần") { startBodyDrawing(BodyKind.PANTS) })
        bodyCard.addView(actionButton("Vẽ đầu") { startBodyDrawing(BodyKind.HEAD) })
        root.addView(bodyCard)
        root.addView(space(14))

        val footer = text("MAX tắt: giữ cách xử lý bình thường. MAX bật: tăng độ chi tiết, có giới hạn RAM.",
            12, muted)
        root.addView(footer)
    }

    private fun startDrawing() {
        val bmp = ImageStore.load(this)
        if (bmp == null) {
            Toast.makeText(this, "Hãy chọn ảnh trước", Toast.LENGTH_SHORT).show()
            return
        }
        val svc = AutoDrawService.instance
        val runner = svc?.runner
        val overlay = svc?.overlay
        if (runner == null || overlay == null) {
            Toast.makeText(this, "Hãy bật dịch vụ Trợ năng trước", Toast.LENGTH_LONG).show()
            return
        }
        val cal = Calibration.load(this)
        val screen = Screen.current(this)
        val canvas = cal.canvasRect()
        val max = ImageStore.maxQuality(this)
        val ram = if (max) ImageStore.maxRamMb(this) else 0
        val rows = if (max) ImageStore.progressive(this).coerceAtMost(ImageStore.maxRowsForMax(this)) else 0
        val plan = ImagePlanner.plan(
            bmp, canvas.width() / canvas.height(),
            ImageStore.detail(this), rows, ImageStore.fit(this),
            ImagePlanner.isDarkBackground(bmp), max, ram
        )
        val steps = DrawPlan.toSteps(
            plan, cal, screen.width, screen.height, canvas,
            ImageStore.strokeAuto(this), ImageStore.brushMaxPx(this)
        )
        val estimate = DrawPlan.estimateMs(steps)
        overlay.show(estimate, steps.size)
        runner.start(steps)
    }

    private fun startBodyDrawing(kind: BodyKind) {
        val bmp = ImageStore.load(this)
        if (bmp == null) {
            Toast.makeText(this, "Hãy chọn ảnh trước", Toast.LENGTH_SHORT).show()
            return
        }
        val svc = AutoDrawService.instance
        val runner = svc?.runner
        val overlay = svc?.overlay
        if (runner == null || overlay == null) {
            Toast.makeText(this, "Hãy bật dịch vụ Trợ năng trước", Toast.LENGTH_LONG).show()
            return
        }
        val cal = Calibration.load(this)
        val screen = Screen.current(this)
        val canvas = cal.canvasRect()
        val max = ImageStore.maxQuality(this)
        val ram = if (max) ImageStore.maxRamMb(this) else 0
        val rows = if (max) ImageStore.progressive(this).coerceAtMost(ImageStore.maxRowsForMax(this)) else 0
        val session = BodyPlanner.Session(
            bmp, cal, screen.width, screen.height, canvas, kind,
            ImageStore.detail(this), rows, ImageStore.strokeAuto(this),
            ImageStore.brushMaxPx(this), max, ram
        )
        val first = session.stepsFor(0)
        val estimate = DrawPlan.estimateMs(first.second)
        overlay.show(estimate, first.second.size)
        runner.partProvider = { index, done ->
            val result = session.stepsFor(index)
            done(result.second)
        }
        runner.start(first.second)
    }

    private fun runTest() {
        val svc = AutoDrawService.instance
        val runner = svc?.runner
        val overlay = svc?.overlay
        if (runner == null || overlay == null) {
            Toast.makeText(this, "Hãy bật dịch vụ Trợ năng trước", Toast.LENGTH_LONG).show()
            return
        }
        val cal = Calibration.load(this)
        val screen = Screen.current(this)
        val steps = TestPlans.drawTest(cal.canvasRect())
        overlay.show(DrawPlan.estimateMs(steps), steps.size)
        runner.start(steps)
    }

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_IMAGE)
    }

    private fun deleteImage() {
        deleteFile("picked.jpg")
        Toast.makeText(this, "Đã xóa ảnh", Toast.LENGTH_SHORT).show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_IMAGE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val ok = ImageStore.save(this, uri)
            Toast.makeText(this, if (ok) "Đã lưu ảnh" else "Không đọc được ảnh", Toast.LENGTH_SHORT).show()
        }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(15), dp(16), dp(15))
        background = rounded(panel, 18)
        elevation = dp(2).toFloat()
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            setTextColor(white)
            background = rounded(accent, 12)
            setOnClickListener { action() }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(8)
            layoutParams = lp
        }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun space(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_IMAGE = 1001
    }
}
