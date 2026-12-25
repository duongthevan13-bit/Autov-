package com.autodraw.app.image

import android.graphics.Color

/** Xoá "màu pha" ở ranh giới hai mảng (do ảnh được khử răng cưa), vốn không phải màu thật của tranh. */
object Fringe {
    private const val RADIUS = 4
    private const val MAX_OFF_LINE = 56f

    /**
     * Ô nằm ở dải mỏng, có màu nằm GIỮA màu của hai mảng đặc gần đó, được trả về mảng gần màu hơn.
     * Nét mảnh thật (vd. viền đen giữa da và tóc) không nằm giữa hai màu nên được giữ nguyên.
     * [rgb] = màu của từng nhãn.
     */
    fun remove(label: IntArray, w: Int, h: Int, rgb: IntArray) {
        // Ô lõi: ít nhất 7 trong 8 ô xung quanh cùng nhãn (bớt chặt hơn trước, để một đoạn
        // ngắn của nét mảnh cong không bị nhầm là mảng đặc rồi bỏ qua).
        val core = BooleanArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val l = label[i]
            var same = 0
            if (label[i - 1] == l) same++
            if (label[i + 1] == l) same++
            if (label[i - w] == l) same++
            if (label[i + w] == l) same++
            if (label[i - w - 1] == l) same++
            if (label[i - w + 1] == l) same++
            if (label[i + w - 1] == l) same++
            if (label[i + w + 1] == l) same++
            core[i] = same >= 7
        }
        val source = label.copyOf()
        val near = IntArray((2 * RADIUS + 1) * (2 * RADIUS + 1))
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (core[i]) continue
            var n = 0
            var own = false
            for (yy in maxOf(0, y - RADIUS)..minOf(h - 1, y + RADIUS)) {
                for (xx in maxOf(0, x - RADIUS)..minOf(w - 1, x + RADIUS)) {
                    val j = yy * w + xx
                    if (!core[j]) continue
                    val l = source[j]
                    if (l == source[i]) own = true
                    var seen = false
                    for (k in 0 until n) if (near[k] == l) seen = true
                    if (!seen) near[n++] = l
                }
            }
            // Sát một mảng đặc cùng màu thì đó là mép thật của mảng ấy.
            if (own || n < 2) continue
            val c = rgb[source[i]]
            var best = MAX_OFF_LINE
            var pick = -1
            for (a in 0 until n) for (b in a + 1 until n) {
                val p = rgb[near[a]]
                val q = rgb[near[b]]
                val dr = (Color.red(q) - Color.red(p)).toFloat()
                val dg = (Color.green(q) - Color.green(p)).toFloat()
                val db = (Color.blue(q) - Color.blue(p)).toFloat()
                val len = dr * dr + dg * dg + db * db
                if (len < 3600f) continue
                val er = (Color.red(c) - Color.red(p)).toFloat()
                val eg = (Color.green(c) - Color.green(p)).toFloat()
                val eb = (Color.blue(c) - Color.blue(p)).toFloat()
                val t = (er * dr + eg * dg + eb * db) / len
                if (t < 0f || t > 1f) continue
                val xr = er - t * dr
                val xg = eg - t * dg
                val xb = eb - t * db
                val off = kotlin.math.sqrt(xr * xr + xg * xg + xb * xb)
                if (off < best) {
                    best = off
                    pick = if (t < 0.5f) near[a] else near[b]
                }
            }
            if (pick >= 0) label[i] = pick
        }
        mergeBlendColors(label, w, h, rgb)
    }

    /**
     * Gộp cả MÀU pha còn sót: màu hầu như không có mảng đặc nào và nằm giữa hai màu đặc của tranh
     * (vd. các sắc đỏ nhạt giữa đỏ và nền trắng) thì đổi sang màu đặc gần hơn.
     */
    private fun mergeBlendColors(label: IntArray, w: Int, h: Int, rgb: IntArray) {
        val count = IntArray(rgb.size)
        val core = IntArray(rgb.size)
        for (i in label.indices) count[label[i]]++
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val l = label[i]
            if (label[i - 1] == l && label[i + 1] == l && label[i - w] == l && label[i + w] == l) core[l]++
        }
        val solid = rgb.indices.filter { count[it] >= label.size / 200 && core[it] >= count[it] / 2 }
        if (solid.size < 2) return

        val map = IntArray(rgb.size) { it }
        for (l in rgb.indices) {
            if (count[l] == 0 || l in solid || core[l] >= count[l] / 4) continue
            var best = MAX_OFF_LINE
            for (a in solid) for (b in solid) {
                if (a >= b) continue
                val pr = Color.red(rgb[a])
                val pg = Color.green(rgb[a])
                val pb = Color.blue(rgb[a])
                val dr = (Color.red(rgb[b]) - pr).toFloat()
                val dg = (Color.green(rgb[b]) - pg).toFloat()
                val db = (Color.blue(rgb[b]) - pb).toFloat()
                val len = dr * dr + dg * dg + db * db
                if (len < 3600f) continue
                val er = (Color.red(rgb[l]) - pr).toFloat()
                val eg = (Color.green(rgb[l]) - pg).toFloat()
                val eb = (Color.blue(rgb[l]) - pb).toFloat()
                val t = (er * dr + eg * dg + eb * db) / len
                if (t < 0f || t > 1f) continue
                val xr = er - t * dr
                val xg = eg - t * dg
                val xb = eb - t * db
                val off = kotlin.math.sqrt(xr * xr + xg * xg + xb * xb)
                if (off < best) {
                    best = off
                    map[l] = if (t < 0.5f) a else b
                }
            }
        }
        for (i in label.indices) label[i] = map[label[i]]
    }
}
