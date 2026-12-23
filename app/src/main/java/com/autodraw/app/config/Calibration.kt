package com.autodraw.app.config

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import com.autodraw.app.image.ImageStore

/** Kích thước màn hình tham chiếu (Redmi 14C) dùng để suy ra toạ độ mặc định theo tỉ lệ. */
const val REF_W = 720f
const val REF_H = 1640f

/** Nhóm điểm căn. Khi căn nút chỉ hiện một nhóm để các dấu + không chồng lên nhau. */
enum class Group(val label: String, val short: String, val hint: String) {
    TOOLS("Công cụ & Cọ", "Công cụ", "Màn hình vẽ chính; mở hàng loại cọ"),
    COLOR("Bảng màu HSVA", "Màu", "Hãy mở bảng màu trong HiPaint trước"),
    LAYERS("Bảng Lớp", "Lớp", "Mở bảng Lớp (và menu ⚙ của lớp) trong HiPaint")
}

/**
 * Các điểm cần căn trên giao diện HiPaint. Toạ độ mặc định lấy từ ảnh chụp mẫu (720x1640),
 * được lưu dưới dạng TỈ LỆ (0..1) của màn hình nên đổi máy/độ phân giải vẫn dùng được.
 */
enum class Target(
    val short: String,
    val label: String,
    refX: Float,
    refY: Float,
    vararg groupsIn: Group
) {
    // ----- Nhóm 1: thanh công cụ & cọ -----
    TOOL_PEN("Bút", "Công cụ: bút", 96f, 1420f, Group.TOOLS),
    TOOL_ERASER("Tẩy", "Công cụ: tẩy", 184f, 1420f, Group.TOOLS),
    BTN_COLOR("Màu", "Nút mở bảng màu", 544f, 1420f, Group.TOOLS),
    BTN_LAYERS("Lớp", "Nút mở bảng lớp", 624f, 1420f, Group.TOOLS),
    BRUSH_TYPE_FIRST("Cọ1", "Loại cọ đầu tiên (hàng trên thanh công cụ)", 96f, 1288f, Group.TOOLS),
    BRUSH_TYPE_LAST("Cọ7", "Loại cọ thứ 7 (cuối hàng)", 624f, 1288f, Group.TOOLS),
    BRUSH_SIZE_MIN("Cỡ-", "Thanh cỡ cọ: đầu trái", 60f, 1191f, Group.TOOLS),
    BRUSH_SIZE_MAX("Cỡ+", "Thanh cỡ cọ: đầu phải", 576f, 1191f, Group.TOOLS),
    /** Giữa chip đầu tiên của thanh tab bộ phận (Ngực / Eo / Tóc mái…) ở trên canvas; chỉ cần đúng hàng (y). */
    PART_TAB("Tab", "Tab bộ phận đầu tiên (hàng tab trên canvas)", 104f, 212f, Group.TOOLS),

    // ----- Nhóm 2: bảng màu HSVA -----
    HUE_MIN("H-", "Thanh H: đầu trái", 223.5f, 755f, Group.COLOR),
    HUE_MAX("H+", "Thanh H: đầu phải", 531.5f, 755f, Group.COLOR),
    SAT_MIN("S-", "Thanh S: đầu trái", 223.5f, 823f, Group.COLOR),
    SAT_MAX("S+", "Thanh S: đầu phải", 531.5f, 823f, Group.COLOR),
    VAL_MIN("V-", "Thanh V: đầu trái", 223.5f, 891f, Group.COLOR),
    VAL_MAX("V+", "Thanh V: đầu phải", 531.5f, 891f, Group.COLOR),
    ALPHA_MIN("A-", "Thanh A: đầu trái", 223.5f, 951f, Group.COLOR),
    ALPHA_MAX("A+", "Thanh A: đầu phải", 535.5f, 951f, Group.COLOR),
    /** Ô xem trước màu trong bảng màu (để app đọc màu thật sau khi chỉnh). Hãy kéo dấu + vào giữa ô đó. */
    COLOR_PREVIEW("Ô màu", "Ô xem trước màu: nửa PHẢI (màu mới) của ô vuông trên cùng bên trái bảng", 207.5f, 285.5f, Group.COLOR),

    // ----- Nhóm 3: lớp (dùng chung điểm "đóng bảng" với nhóm màu) -----
    /** Chip lớp 1 ở thanh dưới cùng. Chip n nằm cách nhau đều đặn; nút "+" luôn nằm ngay sau chip cuối. */
    LAYER_CHIP_1("Lớp1", "Chip lớp 1 (thanh dưới cùng)", 96f, 1564f, Group.LAYERS),
    LAYER_CHIP_2("Lớp2", "Vị trí chip lớp 2 (khoảng cách giữa các chip)", 224f, 1564f, Group.LAYERS),
    LAYER_PANEL_ADD("+", "Nút + trong bảng Lớp (thêm lớp)", 520f, 343f, Group.LAYERS),
    LAYER_ROW_1("Hàng1", "Hàng lớp 1 trong bảng Lớp", 520f, 459f, Group.LAYERS),
    LAYER_ROW_2("Hàng2", "Vị trí hàng lớp 2 (khoảng cách giữa các hàng)", 520f, 587f, Group.LAYERS),
    LAYER_GEAR("⚙", "Bánh răng tuỳ chọn của lớp 1", 663f, 459f, Group.LAYERS),
    LAYER_MENU_MERGE("Hợp", "Menu lớp: Hợp với lớp dưới", 440f, 811f, Group.LAYERS),
    LAYER_MENU_CLIP("Cắt", "Menu lớp: Mặt nạ Cắt", 440f, 907f, Group.LAYERS),
    LAYER_MENU_LOCK("Khoá", "Menu lớp: Khoá độ mờ", 440f, 1003f, Group.LAYERS),
    LAYER_OPACITY_MIN("Mờ-", "Thanh Độ mờ lớp: đầu trái (0%)", 280f, 1157f, Group.LAYERS),
    LAYER_OPACITY_MAX("Mờ+", "Thanh Độ mờ lớp: đầu phải (100%)", 584f, 1157f, Group.LAYERS),

    /** Chạm vào vùng trống (tối, không phải canvas) để đóng popup khi bấm lại icon không đóng được. */
    CLOSE_EMPTY("Đóng", "Vùng trống để đóng bảng/popup", 50f, 250f, Group.COLOR, Group.LAYERS),

    /** Nút hoàn tác (mũi tên cong sang trái) ở thanh trên cùng; dùng để gỡ nét đổ màu bị tràn. */
    UNDO("↶", "Nút hoàn tác (mũi tên cong trái, thanh trên cùng)", 312f, 122f, Group.TOOLS);

    val groups: Set<Group> = groupsIn.toSet()
    val defaultFx: Float = refX / REF_W
    val defaultFy: Float = refY / REF_H
}

/** Lưu/đọc cấu hình toạ độ (tỉ lệ 0..1 của màn hình) bằng SharedPreferences. */
class Calibration(context: Context) {
    private val app = context.applicationContext

    /** Đang ở mục "Vẽ quần áo": màn đó không có thanh khung hình nên công cụ và bảng màu nằm thấp hơn. */
    private val clothes: Boolean get() = ImageStore.bodyMode(app) != 0

    /** Toạ độ lưu riêng cho từng mục; "2" để bỏ qua toạ độ lưu từ bản cũ. */
    private fun key(t: Target) = "${t.name}2" + if (clothes) "_clothes" else ""

    private fun defaultY(t: Target): Float {
        val shifted = t.ordinal <= Target.BRUSH_SIZE_MAX.ordinal ||
            t.ordinal in Target.HUE_MIN.ordinal..Target.ALPHA_MAX.ordinal
        return t.defaultFy + if (clothes && shifted) 132f / REF_H else 0f
    }

    private val prefs = context.applicationContext
        .getSharedPreferences("calibration", Context.MODE_PRIVATE)

    fun point(t: Target): PointF = PointF(
        prefs.getFloat("${key(t)}_x", t.defaultFx),
        prefs.getFloat("${key(t)}_y", defaultY(t))
    )

    fun setPoint(t: Target, fx: Float, fy: Float) {
        prefs.edit().putFloat("${key(t)}_x", fx).putFloat("${key(t)}_y", fy).apply()
    }

    /** Vị trí thứ [index] (từ 0) trên hàng cách đều đi từ [first] sang [second] (vd. chip lớp, hàng lớp). */
    fun stepped(first: Target, second: Target, index: Int): PointF {
        val a = point(first)
        val b = point(second)
        return PointF(a.x + (b.x - a.x) * index, a.y + (b.y - a.y) * index)
    }

    /** Vị trí thứ [index] trong [count] mục chia đều từ [first] tới [last] (vd. 7 loại cọ). */
    fun spread(first: Target, last: Target, index: Int, count: Int): PointF {
        val a = point(first)
        val b = point(last)
        val t = if (count <= 1) 0f else index.toFloat() / (count - 1)
        return PointF(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    }

    fun canvas(): RectF = RectF(
        prefs.getFloat("canvas_l", DEF_L),
        prefs.getFloat("canvas_t", DEF_T),
        prefs.getFloat("canvas_r", DEF_R),
        prefs.getFloat("canvas_b", DEF_B)
    )

    fun setCanvas(r: RectF) {
        prefs.edit()
            .putFloat("canvas_l", r.left).putFloat("canvas_t", r.top)
            .putFloat("canvas_r", r.right).putFloat("canvas_b", r.bottom)
            .apply()
    }

    fun reset() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val DEF_L = 40f / REF_W
        const val DEF_T = 372f / REF_H
        const val DEF_R = 680f / REF_W
        const val DEF_B = 1012f / REF_H
    }
}
