package com.autodraw.app.image

import kotlin.math.hypot

/** Xử lý ảnh đã có sẵn viền đen: lấy đường GIỮA của mỗi nét để vẽ một lần, và bo mượt mép mảng màu. */
object LineArt {
    private const val DARK_LUM = 80f
    private const val CONTRAST = 25f
    /** Mảng tối dày hơn 2*THICK+1 ô (lông mi, áo tối) không phải nét viền: để cho lớp tô. */
    private const val THICK = 5
    private const val MIN_EDGE_CELLS = 24f

    class Result(
        /** Đường giữa (mảnh 1 ô) của các nét. */
        val skeleton: BooleanArray,
        val lines: List<ImagePlanner.Line>,
        /** Các ô thuộc nét viền: lớp tô sẽ lấp bằng màu bên cạnh. */
        val covered: BooleanArray
    )

    /** [lum] là độ sáng của ảnh trước khi làm rõ. Trả về null nếu ảnh không có viền đen sẵn. */
    fun find(lum: FloatArray, w: Int, h: Int, paper: BooleanArray): Result? {
        val mean = ImageAnalyzer.boxBlur(lum, w, h, THICK + 2)
        val dark = BooleanArray(w * h) { !paper[it] && lum[it] < DARK_LUM }

        // Phần dày: co vào rồi nở ra, sau đó loại khỏi các nét.
        val core = morph(dark, w, h, THICK, true)
        val thick = morph(core, w, h, THICK + 1, false)
        val line = BooleanArray(w * h) { dark[it] && !thick[it] && mean[it] - lum[it] > CONTRAST }

        if (line.count { it } < w + h) return null

        val skeleton = thin(line.copyOf(), w, h)
        val lines = LineTracer.trace(skeleton, w, h)
        if (lines.isEmpty()) return null

        // Chỉ xoá khỏi lớp tô những chỗ chắc chắn sẽ được nét đè lên (chấm nhỏ thì giữ lại).
        val drawn = BooleanArray(w * h)
        for (ln in lines) {
            for (i in 1 until ln.xy.size / 2) {
                val ax = ln.xy[2 * i - 2]
                val ay = ln.xy[2 * i - 1]
                val dx = ln.xy[2 * i] - ax
                val dy = ln.xy[2 * i + 1] - ay
                val n = hypot(dx, dy).toInt() + 1
                for (s in 0..n) {
                    val x = (ax + dx * s / n).toInt().coerceIn(0, w - 1)
                    val y = (ay + dy * s / n).toInt().coerceIn(0, h - 1)
                    drawn[y * w + x] = true
                }
            }
        }
        val near = morph(drawn, w, h, THICK, false)
        // Nở thêm 1 ô để xoá luôn viền mờ quanh nét.
        val wide = morph(line, w, h, 1, false)
        val covered = BooleanArray(w * h) { wide[it] && near[it] }
        return Result(skeleton, lines, covered)
    }

    /** Lấp các ô [covered] bằng nhãn màu của ô bên cạnh, lan dần từ ngoài vào. */
    fun fillUnder(label: IntArray, covered: BooleanArray, w: Int, h: Int) {
        val todo = covered.copyOf()
        repeat(THICK * 2) {
            val done = ArrayList<Int>()
            for (i in todo.indices) {
                if (!todo[i]) continue
                val x = i % w
                val j = when {
                    x > 0 && !todo[i - 1] -> i - 1
                    x < w - 1 && !todo[i + 1] -> i + 1
                    i >= w && !todo[i - w] -> i - w
                    i < w * (h - 1) && !todo[i + w] -> i + w
                    else -> -1
                }
                if (j >= 0) {
                    label[i] = label[j]
                    done.add(i)
                }
            }
            for (i in done) todo[i] = false
        }
    }

    /** Đường cong đi theo mép trong của mảng [inside], để che răng cưa của các đoạn tô ngang. */
    fun edges(w: Int, h: Int, inside: (Int) -> Boolean): List<ImagePlanner.Line> {
        var any = false
        val mask = BooleanArray(w * h) { i ->
            val x = i % w
            val edge = inside(i) && (
                (x > 0 && !inside(i - 1)) || (x < w - 1 && !inside(i + 1)) ||
                    (i >= w && !inside(i - w)) || (i < w * (h - 1) && !inside(i + w))
                )
            if (edge) any = true
            edge
        }
        if (!any) return emptyList()
        return LineTracer.trace(mask, w, h).filter { ln ->
            var len = 0f
            for (i in 1 until ln.xy.size / 2) {
                len += hypot(ln.xy[2 * i] - ln.xy[2 * i - 2], ln.xy[2 * i + 1] - ln.xy[2 * i - 1])
            }
            len >= MIN_EDGE_CELLS
        }
    }

    /** [erode] = co mảng lại [r] ô; ngược lại là nở ra [r] ô (cửa sổ vuông, tính theo hàng rồi cột). */
    private fun morph(src: BooleanArray, w: Int, h: Int, r: Int, erode: Boolean): BooleanArray {
        fun pass(a: BooleanArray, lines: Int, len: Int, at: (Int, Int) -> Int): BooleanArray {
            val out = BooleanArray(a.size)
            val sum = IntArray(len + 1)
            for (l in 0 until lines) {
                for (i in 0 until len) sum[i + 1] = sum[i] + if (a[at(l, i)]) 1 else 0
                for (i in 0 until len) {
                    val lo = maxOf(0, i - r)
                    val hi = minOf(len, i + r + 1)
                    val c = sum[hi] - sum[lo]
                    out[at(l, i)] = if (erode) c == hi - lo else c > 0
                }
            }
            return out
        }
        val rows = pass(src, h, w) { y, x -> y * w + x }
        return pass(rows, w, h) { x, y -> y * w + x }
    }

    /** Làm mảnh Zhang-Suen: giữ lại đường giữa rộng 1 ô. Sửa trực tiếp trên [m]. */
    private fun thin(m: BooleanArray, w: Int, h: Int): BooleanArray {
        val remove = ArrayList<Int>()
        var changed = true
        var rounds = 0
        while (changed && rounds++ < 40) {
            changed = false
            for (step in 0..1) {
                remove.clear()
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    val i = y * w + x
                    if (!m[i]) continue
                    val p = booleanArrayOf(
                        m[i - w], m[i - w + 1], m[i + 1], m[i + w + 1],
                        m[i + w], m[i + w - 1], m[i - 1], m[i - w - 1]
                    )
                    var b = 0
                    var a = 0
                    for (k in 0 until 8) {
                        if (p[k]) b++
                        if (!p[k] && p[(k + 1) % 8]) a++
                    }
                    if (b !in 2..6 || a != 1) continue
                    val ok = if (step == 0) !(p[0] && p[2] && p[4]) && !(p[2] && p[4] && p[6])
                    else !(p[0] && p[2] && p[6]) && !(p[0] && p[4] && p[6])
                    if (ok) remove.add(i)
                }
                for (i in remove) m[i] = false
                if (remove.isNotEmpty()) changed = true
            }
        }
        return m
    }
}
