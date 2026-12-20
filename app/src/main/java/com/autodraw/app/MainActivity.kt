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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Screen
import com.autodraw.app.image.ImageAnalyzer
import com.autodraw.app.image.ImageFilters
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.image.SubjectMask
import com.autodraw.app.service.AutoDrawService
import com.autodraw.app.service.BodyKind
import com.autodraw.app.service.BodyPlanner
import com.autodraw.app.service.DrawPlan
import com.autodraw.app.service.PartPlanner
import com.autodraw.app.service.formatDuration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var info: TextView
    private lateinit var progLabel: TextView
    private lateinit var kindNote: TextView
    private var kindBtns: List<Button> = emptyList()
    private var bodySession: BodyPlanner.Session? = null
    private var planVersion = 0
    private var session: PartPlanner.Session? = null
    private var partIdx = 0
    private var partsMsg = ""

    private val teal = 0xFF00897B.toInt()
    private val ink = 0xFF263238.toInt()
    private val muted = 0xFF607D8B.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ImageAnalyzer.load(this)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * dp
            if (stroke != null) setStroke(px(1), stroke)
        }

        fun lp(top: Int = 0) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = px(top) }

        fun text(s: String, size: Float, bold: Boolean = false, color: Int = ink) = TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

        fun card(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(Color.WHITE, 16, 0xFFDDE6E3.toInt())
            setPadding(px(16), px(14), px(16), px(16))
            elevation = px(2).toFloat()
            layoutParams = lp(12)
        }

        fun stepBtn(num: String, label: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
            text = "$num   $label"
            isAllCaps = false
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(if (filled) Color.WHITE else teal)
            background = if (filled) shape(teal, 14) else shape(Color.WHITE, 14, teal)
            stateListAnimator = null
            minHeight = px(54)
            minimumHeight = px(54)
            setPadding(px(18), 0, px(18), 0)
            layoutParams = lp(10)
            setOnClickListener { onClick() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(20), px(18), px(28))
        }

        // Đầu trang: hình app + tên.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_logo)
            layoutParams = LinearLayout.LayoutParams(px(60), px(60))
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), 0, 0, 0)
        }
        titles.addView(text("VẼ TRANH AUTU", 24f, true))
        titles.addView(text("Vẽ ảnh tự động trong HiPaint", 13f, false, muted))
        header.addView(titles)
        column.addView(header)

        status = text("", 14f, true).apply {
            setPadding(px(14), px(8), px(14), px(8))
            layoutParams = lp(14)
        }
        column.addView(status)

        column.addView(stepBtn("1", "Bật dịch vụ trợ năng", true) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        column.addView(stepBtn("2", "Hiện bảng điều khiển nổi", true) {
            val overlay = AutoDrawService.instance?.overlay
            if (overlay == null) {
                Toast.makeText(this, "Hãy bật dịch vụ trợ năng VẼ TRANH AUTU trước", Toast.LENGTH_LONG).show()
            } else {
                overlay.show()
                moveTaskToBack(true)
            }
        })
        column.addView(stepBtn("3", "Chọn ảnh", true) {
            val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(Intent.createChooser(i, "Chọn ảnh"), REQ_IMAGE)
        })
        // Chú ý khi thêm ảnh: nền bỏ đi phải là màu tím rất nhạt.
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(0xFFF3E5F5.toInt(), 12, 0xFFCE93D8.toInt())
            setPadding(px(12), px(10), px(12), px(10))
            layoutParams = lp(10)
            addView(View(this@MainActivity).apply {
                background = shape(ImagePlanner.PAPER_PURPLE, 6, 0xFF9C27B0.toInt())
                layoutParams = LinearLayout.LayoutParams(px(36), px(36))
            })
            addView(text(
                "⚠ Chú ý: phần nền muốn BỎ (không vẽ) phải là một màu phẳng tím rất nhạt, độ đậm 1–5% (ví dụ ${ImagePlanner.PAPER_HEX}). " +
                    "Màu trắng giờ được VẼ như mọi màu khác. Ảnh PNG có phần trong suốt cũng được bỏ phần đó.",
                12f, false, 0xFF4A148C.toInt()
            ).apply { setPadding(px(12), 0, 0, 0) })
        })

        // Thẻ cài đặt: chỉ còn Progressive (các mục khác đã cố định).
        val settings = card()
        settings.addView(text("Cài đặt vẽ", 16f, true))
        settings.addView(text("Cố định: Khung toàn bộ ảnh · Nét thủ công", 12f, false, muted).apply {
            setPadding(0, px(2), 0, px(8))
        })
        // Kiểu vẽ: ảnh thường hoặc vẽ nhân vật theo tab bộ phận (Áo / Quần / Đầu).
        settings.addView(text("Kiểu vẽ", 14f, true).apply { setPadding(0, px(4), 0, px(6)) })
        val kindRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(0)
        }
        kindBtns = listOf("Ảnh thường", "👕 Áo", "👖 Quần", "🙂 Đầu").mapIndexed { i, t ->
            Button(this).apply {
                text = t
                isAllCaps = false
                textSize = 12f
                stateListAnimator = null
                minHeight = px(44)
                minimumHeight = px(44)
                minWidth = 0
                minimumWidth = 0
                setPadding(px(4), 0, px(4), 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = px(6)
                }
                setOnClickListener {
                    ImageStore.setBodyMode(this@MainActivity, i)
                    styleKindBtns()
                    refreshPreview()
                }
            }
        }
        kindBtns.forEach { kindRow.addView(it) }
        settings.addView(kindRow)
        kindNote = text("", 12f, false, muted).apply { setPadding(0, px(6), 0, px(6)) }
        settings.addView(kindNote)
        styleKindBtns()

        settings.addView(text("Bộ lọc ảnh", 13f, true).apply { setPadding(0, px(8), 0, px(2)) })
        settings.addView(text("Áp dụng đồng nhất cho ảnh xem trước và ảnh dùng để vẽ.", 11f, false, muted))
        val filterSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                ImageFilters.PRESET_NAMES.toList()
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ImageStore.filterMode(this@MainActivity))
        }
        settings.addView(filterSpinner)
        filterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ImageStore.filterMode(this@MainActivity) != position) {
                    ImageStore.setFilterMode(this@MainActivity, position)
                    refreshPreview()
                }
            }
        }

        settings.addView(text("Phân tích ảnh thông minh", 13f, true).apply { setPadding(0, px(8), 0, px(2)) })
        settings.addView(text("Tự cân sáng, tăng tương phản và vẽ viền đen cho nét rõ hơn.", 11f, false, muted))
        val smartSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                ImageAnalyzer.LEVEL_NAMES.toList()
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ImageStore.smart(this@MainActivity))
        }
        settings.addView(smartSpinner)
        smartSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ImageStore.smart(this@MainActivity) != position) {
                    ImageStore.setSmart(this@MainActivity, position)
                    refreshPreview()
                }
            }
        }

        settings.addView(text("Tách chủ thể (ML Kit, cần mạng lần đầu)", 13f, true).apply { setPadding(0, px(8), 0, px(2)) })
        settings.addView(text("Nền được đơn giản hoá hoặc bỏ để chủ thể vẽ kỹ hơn. Lỗi mạng thì tự vẽ như thường.", 11f, false, muted))
        val subjectSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                SubjectMask.MODE_NAMES.toList()
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ImageStore.subject(this@MainActivity))
        }
        settings.addView(subjectSpinner)
        subjectSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ImageStore.subject(this@MainActivity) != position) {
                    ImageStore.setSubject(this@MainActivity, position)
                    refreshPreview()
                }
            }
        }

        // MAX chỉ bật khi người dùng chủ động chọn; phần chọn RAM chỉ hiện khi MAX bật.
        val maxSwitch = Switch(this).apply {
            text = "Bật chế độ MAX (chi tiết và màu chính xác hơn)"
            textSize = 14f
            setTextColor(ink)
            isChecked = ImageStore.maxQuality(this@MainActivity)
            layoutParams = lp(8)
        }
        settings.addView(maxSwitch)

        val ramBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp(4)
        }
        ramBox.addView(text("Giới hạn RAM cho MAX", 13f, true))
        val physicalRam = ImageStore.physicalRamMb(this)
        ramBox.addView(text(
            if (physicalRam > 0L) "RAM vật lý: $physicalRam MB. Mức chọn bị giới hạn theo RAM trống và heap còn lại."
            else "Không đọc được RAM vật lý; MAX bị giới hạn ở mức an toàn tối thiểu.",
            11f, false, muted
        ))
        val ramChoices = ImageStore.availableRamChoices(this)
        val ramSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                ramChoices.map { "$it MB" }
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ramChoices.indexOf(ImageStore.maxRamMb(this@MainActivity)).coerceAtLeast(0))
        }
        ramBox.addView(ramSpinner)
        settings.addView(ramBox)
        ramBox.visibility = if (ImageStore.maxQuality(this)) View.VISIBLE else View.GONE

        var progressiveBarForRam: SeekBar? = null
        ramSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selectedMb = ramChoices[position]
                if (ImageStore.maxRamMb(this@MainActivity) != selectedMb) {
                    ImageStore.setMaxRamMb(this@MainActivity, selectedMb)
                    progressiveBarForRam?.let { bar ->package com.autodraw.app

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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.autodraw.app.config.Calibration
import com.autodraw.app.config.Screen
import com.autodraw.app.image.ImageAnalyzer
import com.autodraw.app.image.ImageFilters
import com.autodraw.app.image.ImagePlanner
import com.autodraw.app.image.ImageStore
import com.autodraw.app.image.SubjectMask
import com.autodraw.app.service.AutoDrawService
import com.autodraw.app.service.BodyKind
import com.autodraw.app.service.BodyPlanner
import com.autodraw.app.service.DrawPlan
import com.autodraw.app.service.PartPlanner
import com.autodraw.app.service.formatDuration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var info: TextView
    private lateinit var progLabel: TextView
    private lateinit var kindNote: TextView
    private var kindBtns: List<Button> = emptyList()
    private var bodySession: BodyPlanner.Session? = null
    private var planVersion = 0
    private var session: PartPlanner.Session? = null
    private var partIdx = 0
    private var partsMsg = ""

    private val teal = 0xFF00897B.toInt()
    private val ink = 0xFF263238.toInt()
    private val muted = 0xFF607D8B.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ImageAnalyzer.load(this)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * dp
            if (stroke != null) setStroke(px(1), stroke)
        }

        fun lp(top: Int = 0) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = px(top) }

        fun text(s: String, size: Float, bold: Boolean = false, color: Int = ink) = TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

        fun card(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(Color.WHITE, 16, 0xFFDDE6E3.toInt())
            setPadding(px(16), px(14), px(16), px(16))
            elevation = px(2).toFloat()
            layoutParams = lp(12)
        }

        fun stepBtn(num: String, label: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
            text = "$num   $label"
            isAllCaps = false
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(if (filled) Color.WHITE else teal)
            background = if (filled) shape(teal, 14) else shape(Color.WHITE, 14, teal)
            stateListAnimator = null
            minHeight = px(54)
            minimumHeight = px(54)
            setPadding(px(18), 0, px(18), 0)
            layoutParams = lp(10)
            setOnClickListener { onClick() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(20), px(18), px(28))
        }

        // Đầu trang: hình app + tên.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_logo)
            layoutParams = LinearLayout.LayoutParams(px(60), px(60))
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), 0, 0, 0)
        }
        titles.addView(text("VẼ TRANH AUTU", 24f, true))
        titles.addView(text("Vẽ ảnh tự động trong HiPaint", 13f, false, muted))
        header.addView(titles)
        column.addView(header)

        status = text("", 14f, true).apply {
            setPadding(px(14), px(8), px(14), px(8))
            layoutParams = lp(14)
        }
        column.addView(status)

        column.addView(stepBtn("1", "Bật dịch vụ trợ năng", true) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        column.addView(stepBtn("2", "Hiện bảng điều khiển nổi", true) {
            val overlay = AutoDrawService.instance?.overlay
            if (overlay == null) {
                Toast.makeText(this, "Hãy bật dịch vụ trợ năng VẼ TRANH AUTU trước", Toast.LENGTH_LONG).show()
            } else {
                overlay.show()
                moveTaskToBack(true)
            }
        })
        column.addView(stepBtn("3", "Chọn ảnh", true) {
            val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(Intent.createChooser(i, "Chọn ảnh"), REQ_IMAGE)
        })
        // Chú ý khi thêm ảnh: nền bỏ đi phải là màu tím rất nhạt.
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(0xFFF3E5F5.toInt(), 12, 0xFFCE93D8.toInt())
            setPadding(px(12), px(10), px(12), px(10))
            layoutParams = lp(10)
            addView(View(this@MainActivity).apply {
                background = shape(ImagePlanner.PAPER_PURPLE, 6, 0xFF9C27B0.toInt())
                layoutParams = LinearLayout.LayoutParams(px(36), px(36))
            })
            addView(text(
                "⚠ Chú ý: phần nền muốn BỎ (không vẽ) phải là một màu phẳng tím rất nhạt, độ đậm 1–5% (ví dụ ${ImagePlanner.PAPER_HEX}). " +
                    "Màu trắng giờ được VẼ như mọi màu khác. Ảnh PNG có phần trong suốt cũng được bỏ phần đó.",
                12f, false, 0xFF4A148C.toInt()
            ).apply { setPadding(px(12), 0, 0, 0) })
        })

        // Thẻ cài đặt: chỉ còn Progressive (các mục khác đã cố định).
        val settings = card()
        settings.addView(text("Cài đặt vẽ", 16f, true))
        settings.addView(text("Cố định: Khung toàn bộ ảnh · Nét thủ công", 12f, false, muted).apply {
            setPadding(0, px(2), 0, px(8))
        })
        // Kiểu vẽ: ảnh thường hoặc vẽ nhân vật theo tab bộ phận (Áo / Quần / Đầu).
        settings.addView(text("Kiểu vẽ", 14f, true).apply { setPadding(0, px(4), 0, px(6)) })
        val kindRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(0)
        }
        kindBtns = listOf("Ảnh thường", "👕 Áo", "👖 Quần", "🙂 Đầu").mapIndexed { i, t ->
            Button(this).apply {
                text = t
                isAllCaps = false
                textSize = 12f
                stateListAnimator = null
                minHeight = px(44)
                minimumHeight = px(44)
                minWidth = 0
                minimumWidth = 0
                setPadding(px(4), 0, px(4), 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = px(6)
                }
                setOnClickListener {
                    ImageStore.setBodyMode(this@MainActivity, i)
                    styleKindBtns()
                    refreshPreview()
                }
            }
        }
        kindBtns.forEach { kindRow.addView(it) }
        settings.addView(kindRow)
        kindNote = text("", 12f, false, muted).apply { setPadding(0, px(6), 0, px(6)) }
        settings.addView(kindNote)
        styleKindBtns()

        settings.addView(text("Bộ lọc ảnh", 13f, true).apply { setPadding(0, px(8), 0, px(2)) })
        settings.addView(text("Áp dụng đồng nhất cho ảnh xem trước và ảnh dùng để vẽ.", 11f, false, muted))
        val filterSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                ImageFilters.PRESET_NAMES.toList()
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ImageStore.filterMode(this@MainActivity))
        }
        settings.addView(filterSpinner)
        filterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ImageStore.filterMode(this@MainActivity) != position) {
                    ImageStore.setFilterMode(this@MainActivity, position)
                    refreshPreview()
                }
            }
        }

        settings.addView(text("Phân tích ảnh thông minh", 13f, true).apply { setPadding(0, px(8), 0, px(2)) })
        settings.addView(text("Tự cân sáng, tăng tương phản và vẽ viền đen cho nét rõ hơn.", 11f, false, muted))
        val smartSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                ImageAnalyzer.LEVEL_NAMES.toList()
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ImageStore.smart(this@MainActivity))
        }
        settings.addView(smartSpinner)
        smartSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ImageStore.smart(this@MainActivity) != position) {
                    ImageStore.setSmart(this@MainActivity, position)
                    refreshPreview()
                }
            }
        }

        settings.addView(text("Tách chủ thể (ML Kit, cần mạng lần đầu)", 13f, true).apply { setPadding(0, px(8), 0, px(2)) })
        settings.addView(text("Nền được đơn giản hoá hoặc bỏ để chủ thể vẽ kỹ hơn. Lỗi mạng thì tự vẽ như thường.", 11f, false, muted))
        val subjectSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                SubjectMask.MODE_NAMES.toList()
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ImageStore.subject(this@MainActivity))
        }
        settings.addView(subjectSpinner)
        subjectSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ImageStore.subject(this@MainActivity) != position) {
                    ImageStore.setSubject(this@MainActivity, position)
                    refreshPreview()
                }
            }
        }

        // MAX chỉ bật khi người dùng chủ động chọn; phần chọn RAM chỉ hiện khi MAX bật.
        val maxSwitch = Switch(this).apply {
            text = "Bật chế độ MAX (chi tiết và màu chính xác hơn)"
            textSize = 14f
            setTextColor(ink)
            isChecked = ImageStore.maxQuality(this@MainActivity)
            layoutParams = lp(8)
        }
        settings.addView(maxSwitch)

        val ramBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp(4)
        }
        ramBox.addView(text("Giới hạn RAM cho MAX", 13f, true))
        val physicalRam = ImageStore.physicalRamMb(this)
        ramBox.addView(text(
            if (physicalRam > 0L) "RAM vật lý: $physicalRam MB. Mức chọn bị giới hạn theo RAM trống và heap còn lại."
            else "Không đọc được RAM vật lý; MAX bị giới hạn ở mức an toàn tối thiểu.",
            11f, false, muted
        ))
        val ramChoices = ImageStore.availableRamChoices(this)
        val ramSpinner = Spinner(this).apply {
            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                ramChoices.map { "$it MB" }
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            this.adapter = adapter
            setSelection(ramChoices.indexOf(ImageStore.maxRamMb(this@MainActivity)).coerceAtLeast(0))
        }
        ramBox.addView(ramSpinner)
        settings.addView(ramBox)
        ramBox.visibility = if (ImageStore.maxQuality(this)) View.VISIBLE else View.GONE

        var progressiveBarForRam: SeekBar? = null
        ramSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selectedMb = ramChoices[position]
                if (ImageStore.maxRamMb(this@MainActivity) != selectedMb) {
                    ImageStore.setMaxRamMb(this@MainActivity, selectedMb)
                    progressiveBarForRam?.let { bar ->
                                                bar.max = ImageStore.maxProgressive(this@MainActivity)
                        bar.progress = ImageStore.progressive(this@MainActivity)
                    }
                    updateProgLabel()
                    refreshPreview()
                }
            }
        }
        progLabel = text("", 13f)
        settings.addView(progLabel)
        val progressiveBar = SeekBar(this).apply {
            max = ImageStore.maxProgressive(this@MainActivity)
            progress = ImageStore.progressive(this@MainActivity)
            progressTintList = ColorStateList.valueOf(teal)
            thumbTintList = ColorStateList.valueOf(teal)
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
        }
        settings.addView(progressiveBar)
        progressiveBarForRam = progressiveBar
        maxSwitch.setOnCheckedChangeListener { _, enabled ->
            ImageStore.setMaxQuality(this@MainActivity, enabled)
            ramBox.visibility = if (enabled) View.VISIBLE else View.GONE
            progressiveBar.max = ImageStore.maxProgressive(this@MainActivity)
            progressiveBar.progress = ImageStore.progressive(this@MainActivity)
            updateProgLabel()
            refreshPreview()
        }
        column.addView(settings)

        // Thẻ xem trước.
        val previewCard = card()
        previewCard.addView(text("Xem trước", 16f, true))
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { showNextPart() }
            adjustViewBounds = true
            background = shape(0xFFF3F6F5.toInt(), 12)
            setPadding(px(6), px(6), px(6), px(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(300)).apply {
                topMargin = px(10)
            }
        }
        previewCard.addView(preview)
        info = text("", 13f, false, muted).apply { setPadding(0, px(10), 0, 0) }
        previewCard.addView(info)
        column.addView(previewCard)

        column.addView(stepBtn("↺", "Đặt lại toạ độ về mặc định", false) {
            Calibration(this).reset()
            Toast.makeText(this, "Đã đặt lại toạ độ", Toast.LENGTH_SHORT).show()
            refreshPreview()
        }.apply { layoutParams = lp(16) })

        // Hướng dẫn: bấm tiêu đề để mở / đóng.
        val guide = card()
        val guideBody = text(
            "• Bật dịch vụ VẼ TRANH AUTU trong Cài đặt trợ năng.\n" +
                "• Nếu Android chặn: Cài đặt → Ứng dụng → VẼ TRANH AUTU → ⋮ → \"Cho phép cài đặt bị hạn chế\", rồi bật lại.\n" +
                "• Mở HiPaint, dùng bảng nổi. Bảng có 4 nhóm, bấm tên nhóm để mở:\n" +
                "   🧪 Thử: Vẽ thử (hoa văn nét đen, khoảng 20 giây), Thử nút, Thử lớp, Thử cọ.\n" +
                "   🎨 Vẽ: Vẽ ảnh, Tạm dừng, Dừng.\n" +
                "   🖼 Khung: Khung + bóng (kéo khung, hình hiện ngay trong khung đúng như sẽ vẽ; kéo xong tự lưu), Ẩn.\n" +
                "   🎯 Căn: Công cụ, Màu, Lớp (kéo dấu + vào đúng nút).\n" +
                "• Chọn ảnh ở đây, xem trước bản gom màu, rồi bấm \"Vẽ ảnh\" trong nhóm Vẽ.\n" +
                "• Progressive: số hàng của lưới vẽ; càng cao càng nét nhưng càng lâu. 0 = tự động.\n" +
                "• Nền bỏ đi (không vẽ) = màu tím rất nhạt độ đậm 1–5%, ví dụ #FCF9FD. Muốn bỏ nền nào thì tô nền đó đúng màu này (hoặc dùng PNG nền trong suốt). Màu trắng sẽ được vẽ.\n" +
                "• Viết liền: các đoạn cùng màu nằm cạnh nhau được vẽ bằng một nét liền; bút chỉ nhấc lên khi đổi màu hoặc hết đường nối.\n" +
                "• Hai loại bút: màu tối (nét viền, lông mi, đường nét khó) vẽ bằng loại bút thứ 1; các màu phủ diện tích vẽ bằng loại bút thứ 2 (trong hàng 7 loại bút của HiPaint). Bắt đầu hãy để HiPaint đang chọn bút thứ 1. Nếu app bấm sai loại bút, căn lại hai điểm Cọ1 và Cọ7 ở nhóm Căn: Công cụ.\n" +
                "• Ảnh nền đen (logo trắng trên nền đen) sẽ coi nền đen là giấy: chỉ vẽ phần sáng.\n" +
                "• Trước khi vẽ: chọn bút, màu mặc định (H=S=V=0), canvas trống và nền đúng màu của ảnh.",
            13f, false, muted
        ).apply {
            setPadding(0, px(8), 0, 0)
            visibility = View.GONE
        }
        val guideTitle = text("Cách dùng  ▸", 16f, true).apply {
            setOnClickListener {
                val open = guideBody.visibility != View.VISIBLE
                guideBody.visibility = if (open) View.VISIBLE else View.GONE
                text = if (open) "Cách dùng  ▾" else "Cách dùng  ▸"
            }
        }
        guide.addView(guideTitle)
        guide.addView(guideBody)
        column.addView(guide)

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(0xFFF3F6F5.toInt())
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
                        session = null
                        bodySession = null
                        info.text = "Chưa chọn ảnh."
                    }
                }
            } else {
                try {
                    val (w, h) = Screen.realSize(ctx)
                    val cal = Calibration(ctx)
                    val c = cal.canvas()
                    val px = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
                    val maxQuality = ImageStore.maxQuality(ctx)
                    val safeRamMb = ImageStore.effectiveRamBudgetMb(ctx, ImageStore.maxRamMb(ctx))
                    val ultraRowsAllowed = ImageStore.canUse2500Rows(ctx)
                    val rows = ImagePlanner.effectiveRows(
                        ImageStore.progressive(ctx), px.height(), maxQuality,
                        safeRamMb, ultraRowsAllowed, px.width() / px.height()
                    )
                    val mode = ImageStore.bodyMode(ctx)
                    if (mode != 0) {
                        val kind = BodyKind.values()[mode - 1]
                        val bs = BodyPlanner.Session(
                            bmp, cal, w, h, px, kind, ImageStore.detail(ctx), rows,
                            ImageStore.strokeAuto(ctx), ImageStore.brushMaxPx(ctx),
                            maxQuality, safeRamMb, ultraRowsAllowed
                        )
                        val (bplan, bsteps) = bs.stepsFor(0)
                        val bms = DrawPlan.estimateMs(bsteps, DrawPlan.strokeTimeScale(ctx)) * bs.count
                        val bfinish = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + bms))
                        val bmsg = "⏱ Ước tính cả ${kind.label}: ${formatDuration(bms)} (vẽ ngay thì xong lúc $bfinish)\n" +
                            "Hình: ảnh đã căn vào khung xương mẫu. Mỗi tab chỉ vẽ phần thuộc bộ phận đó."
                        val line = "Tab 1/${bs.count}: ${kind.parts[0].name} · ${DrawPlan.drawStrokeCount(bsteps)} nét" +
                            (if (bs.count > 1) " (bấm vào hình để xem tab khác)" else "") + "\n$bmsg"
                        runOnUiThread {
                            if (my == planVersion) {
                                bodySession = bs
                                session = null
                                partIdx = 0
                                partsMsg = bmsg
                                preview.setImageBitmap(bplan.preview)
                                info.text = line
                            }
                        }
                        return@Thread
                    }
                    val ss = PartPlanner.Session(
                        bmp, cal, w, h, px, ImageStore.detail(ctx), ImageStore.fit(ctx), rows,
                        ImageStore.strokeAuto(ctx), ImageStore.brushMaxPx(ctx), ImageStore.parts(ctx),
                        maxQuality, safeRamMb, ultraRowsAllowed
                    )
                    // Chỉ xử lý phần 1 để ước tính (các phần còn lại tương tự); xem phần khác khi bấm vào hình.
                    val (plan, steps) = ss.stepsFor(0)
                    val n = ss.count
                    val ms = DrawPlan.estimateMs(steps, DrawPlan.strokeTimeScale(ctx)) * n + ss.frameOverheadMs()
                    val finish = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + ms))
                    val rowPx = (px.height() / plan.gridH).toInt()
                    val msg = "~${DrawPlan.drawStrokeCount(steps)} nét/phần, ${plan.colors.size} màu, lưới ${plan.gridW}×${plan.gridH}\n" +
                        "⏱ Ước tính cả ảnh: ${formatDuration(ms)} (vẽ ngay thì xong lúc $finish)\n" +
                        "Mỗi hàng cao ~$rowPx px. Vùng xám nhạt = nền tím nhạt (1–5%), không vẽ."
                    runOnUiThread {
                        if (my == planVersion) {
                            session = ss
                            bodySession = null
                            partIdx = 0
                            partsMsg = msg
                            preview.setImageBitmap(plan.preview)
                            info.text = partCaption()
                        }
                    }
                } catch (e: Throwable) {
                    runOnUiThread {
                        if (my == planVersion) info.text = "Lỗi xử lý ảnh (thiếu RAM): giảm Progressive."
                    }
                }
            }
        }.start()
    }

    /** Bấm vào hình xem trước: gom màu và hiện phần kế tiếp (xử lý ở luồng nền, một phần mỗi lần). */
    private fun showNextPart() {
        val bs = bodySession
        if (bs != null) {
            showNextTab(bs)
            return
        }
        val ss = session ?: return
        if (ss.count <= 1) return
        val my = planVersion
        partIdx = (partIdx + 1) % ss.count
        val idx = partIdx
        info.text = "Đang xử lý phần ${idx + 1}…"
        Thread {
            try {
                val plan = ss.planOnly(idx)
                runOnUiThread {
                    if (my == planVersion && idx == partIdx) {
                        preview.setImageBitmap(plan.preview)
                        info.text = partCaption()
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread { info.text = "Lỗi xử lý phần ${idx + 1} (thiếu RAM)." }
            }
        }.start()
    }

    /** Chế độ Áo / Quần / Đầu: bấm vào hình để xem số nét của tab kế tiếp. */
    private fun showNextTab(bs: BodyPlanner.Session) {
        if (bs.count <= 1) return
        val my = planVersion
        partIdx = (partIdx + 1) % bs.count
        val idx = partIdx
        Thread {
            try {
                val (_, st) = bs.stepsFor(idx)
                val line = "Tab ${idx + 1}/${bs.count}: ${bs.kind.parts[idx].name} · ${DrawPlan.drawStrokeCount(st)} nét " +
                    "(bấm vào hình để xem tab khác)\n$partsMsg"
                runOnUiThread { if (my == planVersion && idx == partIdx) info.text = line }
            } catch (e: Throwable) {
                runOnUiThread { info.text = "Lỗi xử lý tab ${idx + 1} (thiếu RAM)." }
            }
        }.start()
    }

    private fun styleKindBtns() {
        val sel = ImageStore.bodyMode(this)
        val d = resources.displayMetrics.density
        kindBtns.forEachIndexed { i, b ->
            val on = i == sel
            b.background = GradientDrawable().apply {
                setColor(if (on) teal else Color.WHITE)
                cornerRadius = 12 * d
                setStroke(d.toInt().coerceAtLeast(1), teal)
            }
            b.setTextColor(if (on) Color.WHITE else teal)
        }
        kindNote.text = if (sel == 0) {
            "Vẽ ảnh bình thường trên khung HiPaint."
        } else {
            val kind = BodyKind.values()[sel - 1]
            "${kind.label}: mở đúng màn hình ${kind.label.lowercase()} trong HiPaint, để tab đầu tiên đang chọn " +
                "(${kind.parts.joinToString(" → ") { it.name }}), rồi bấm “Vẽ ảnh” trên bảng nổi. " +
                "App tự cắt ảnh theo từng bộ phận và chuyển tab. Chế độ này không chia 16 mảnh."
        }
    }

    private fun partCaption(): String {
        val n = session?.count ?: 1
        return if (n > 1) "Phần ${partIdx + 1}/$n (bấm vào hình để xem phần khác)\n$partsMsg" else partsMsg
    }

    /** Hiện giá trị Progressive đã chọn và số hàng thực tế sẽ dùng (bị chặn bởi canvas / bộ nhớ). */
    private fun updateProgLabel() {
        val lim = ImageStore.progressive(this)
        progLabel.text = if (lim == 0) {
            "Progressive: 0 (tự động)"
        } else {
            val (_, h) = Screen.realSize(this)
            val c = Calibration(this).canvas()
            val maxQuality = ImageStore.maxQuality(this)
            val safeRamMb = ImageStore.effectiveRamBudgetMb(this, ImageStore.maxRamMb(this))
            val ultraRowsAllowed = ImageStore.canUse2500Rows(this)
            val eff = ImagePlanner.effectiveRows(
                lim, (c.bottom - c.top) * h, maxQuality,
                safeRamMb, ultraRowsAllowed, c.width() / c.height()
            )
            val rowLimit = when {
                !maxQuality -> ImagePlanner.NORMAL_MAX_ROWS
                ultraRowsAllowed -> ImagePlanner.ULTRA_MAX_ROWS
                else -> ImagePlanner.MAX_ROWS
            }
            "Progressive: ${lim}p → vẽ $eff hàng" + (if (eff < lim) " (giới hạn $rowLimit hàng theo RAM / chiều cao khung)" else "")
        }
    }

    override fun onResume() {
        super.onResume()
        val on = AutoDrawService.instance != null
        status.text = if (on) "✅ Dịch vụ trợ năng: ĐANG BẬT" else "⚠️ Dịch vụ trợ năng: CHƯA BẬT"
        status.setTextColor(if (on) 0xFF1B5E20.toInt() else 0xFFE65100.toInt())
        status.background = GradientDrawable().apply {
            setColor(if (on) 0xFFE0F2F1.toInt() else 0xFFFFF3E0.toInt())
            cornerRadius = 12 * resources.displayMetrics.density
        }
    }

    private companion object {
        const val REQ_IMAGE = 1001
    }
}
