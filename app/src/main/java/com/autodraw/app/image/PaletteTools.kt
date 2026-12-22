package com.autodraw.app.image

/**
 * Công cụ chỉnh bảng màu sau khi gom màu.
 */
object PaletteTools {
    /**
     * Gộp các cụm màu quá gần nhau (khoảng cách Lab nhỏ hơn [thr]) vào cụm đông hơn.
     * Vùng nền chuyển sắc không còn bị chia thành nhiều dải ngang, màu tô đều và sạch hơn;
     * các mảng sáng/tối/bóng đổ cách nhau xa hơn ngưỡng thì vẫn được giữ riêng.
     * [label] có nhãn k là giấy nền, giữ nguyên.
     */
    fun mergeClose(
        label: IntArray,
        k: Int,
        c0: FloatArray,
        c1: FloatArray,
        c2: FloatArray,
        thr: Float
    ) {
        val cnt = IntArray(k)
        for (l in label) if (l in 0 until k) cnt[l]++

        val order = (0 until k).filter { cnt[it] > 0 }.sortedByDescending { cnt[it] }
        val map = IntArray(k + 1) { it }
        val kept = ArrayList<Int>()
        val t2 = thr * thr

        for (c in order) {
            var target = -1
            var bd = t2
            for (q in kept) {
                val d0 = c0[c] - c0[q]
                val d1 = c1[c] - c1[q]
                val d2 = c2[c] - c2[q]
                val d = d0 * d0 + d1 * d1 + d2 * d2
                if (d < bd) {
                    bd = d
                    target = q
                }
            }
            if (target >= 0) map[c] = target else kept.add(c)
        }

        for (i in label.indices) label[i] = map[label[i]]
    }
}
