package com.autodraw.app.image

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Đổi mặt nạ cạnh (mảnh 1 điểm) thành các đường cong liền mạch:
 *  1. đi dọc cạnh, ưu tiên giữ hướng đi thẳng, nối lại chỗ giao nhau;
 *  2. làm mượt (xoá răng cưa bậc thang), bỏ điểm thừa (Douglas-Peucker), bo tròn (Chaikin);
 *  3. xếp thứ tự các nét theo điểm gần nhất để bút ít phải nhảy xa và không chồng nét.
 *
 * Toạ độ trả về tính theo ô lưới, tâm ô = (x + 0.5, y + 0.5).
 */
object LineTracer {
    // 4 hướng ngang/dọc trước, 4 hướng chéo sau.
    private val DX = intArrayOf(1, 0, -1, 0, 1, -1, -1, 1)
    private val DY = intArrayOf(0, 1, 0, -1, 1, 1, -1, -1)

    private const val MIN_LEN_CELLS = 3.5f
    private const val RECENT = 6

    fun trace(mask: BooleanArray, w: Int, h: Int): List<ImagePlanner.Line> {
        val n = w * h
        val visited = BooleanArray(n)
        val paths = ArrayList<IntArray>()

        fun degree(i: Int): Int {
            val x = i % w
            val y = i / w
            var d = 0
            for (k in 0 until 8) {
                val nx = x + DX[k]
                val ny = y + DY[k]
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                if (mask[ny * w + nx]) d++
            }
            return d
        }

        // Đi từ điểm start theo một hướng; trả về các điểm kế tiếp (không gồm start).
        fun walk(start: Int): ArrayList<Int> {
            val out = ArrayList<Int>()
            var cur = start
            var dx = 0
            var dy = 0

            while (true) {
                val cx = cur % w
                val cy = cur / w
                var best = -1
                var bestK = -1
                var bestScore = -100f

                for (k in 0 until 8) {
                    val nx = cx + DX[k]
                    val ny = cy + DY[k]
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (!mask[j] || visited[j]) continue
                    val score = (dx * DX[k] + dy * DY[k]).toFloat() - if (k >= 4) 0.3f else 0f
                    if (score > bestScore) {
                        bestScore = score
                        best = j
                        bestK = k
                    }
                }

                if (best < 0) break

                val bx = best % w
                val by = best / w
                // Điểm góc thừa (kề cả điểm hiện tại lẫn điểm kế) coi như đã đi qua để khỏi sinh nét lẻ.
                for (k in 0 until 8) {
                    val nx = cx + DX[k]
                    val ny = cy + DY[k]
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (j == best || !mask[j] || visited[j]) continue
                    if (abs(nx - bx) <= 1 && abs(ny - by) <= 1) visited[j] = true
                }

                visited[best] = true
                out.add(best)
                dx = DX[bestK]
                dy = DY[bestK]
                cur = best
            }

            // Hết đường: nếu chạm một đường đã vẽ (chỗ giao nhau hoặc khép vòng) thì nối vào cho khỏi hở.
            if (out.size >= 3) {
                val cx = cur % w
                val cy = cur / w
                val recentFrom = max(0, out.size - RECENT)
                for (k in 0 until 8) {
                    val nx = cx + DX[k]
                    val ny = cy + DY[k]
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (!mask[j] || !visited[j]) continue
                    var recent = j == start
                    for (q in recentFrom until out.size) if (out[q] == j) recent = true
                    if (!recent) {
                        out.add(j)
                        break
                    }
                }
            }
            return out
        }

        for (pass in 0..1) {
            for (i in 0 until n) {
                if (!mask[i] || visited[i]) continue
                if (pass == 0 && degree(i) != 1) continue
                visited[i] = true
                val fwd = walk(i)
                val bwd = walk(i)
                val total = bwd.size + 1 + fwd.size
                if (total < 4) continue
                val arr = IntArray(total)
                var p = 0
                for (q in bwd.indices.reversed()) arr[p++] = bwd[q]
                arr[p++] = i
                for (q in fwd) arr[p++] = q
                paths.add(arr)
            }
        }

        val lines = ArrayList<ImagePlanner.Line>()
        for (path in paths) {
            val pts = FloatArray(path.size * 2)
            for (q in path.indices) {
                pts[2 * q] = (path[q] % w) + 0.5f
                pts[2 * q + 1] = (path[q] / w) + 0.5f
            }
            var sm = smooth(pts, 2)
            sm = simplify(sm, 0.3f)
            sm = chaikin(sm)
            if (length(sm) >= MIN_LEN_CELLS && sm.size >= 4) lines.add(ImagePlanner.Line(sm))
        }
        return order(lines)
    }

    private fun length(p: FloatArray): Float {
        var s = 0f
        for (i in 1 until p.size / 2) s += hypot(p[2 * i] - p[2 * i - 2], p[2 * i + 1] - p[2 * i - 1])
        return s
    }

    /** Làm mượt bằng trọng số 1-2-1, giữ nguyên hai đầu. */
    private fun smooth(src: FloatArray, passes: Int): FloatArray {
        var a = src
        val n = src.size / 2
        if (n < 3) return a
        repeat(passes) {
            val b = a.copyOf()
            for (i in 1 until n - 1) {
                b[2 * i] = (a[2 * i - 2] + 2f * a[2 * i] + a[2 * i + 2]) / 4f
                b[2 * i + 1] = (a[2 * i - 1] + 2f * a[2 * i + 1] + a[2 * i + 3]) / 4f
            }
            a = b
        }
        return a
    }

    /** Douglas-Peucker (không đệ quy): bỏ các điểm lệch khỏi đường thẳng ít hơn [eps] ô. */
    private fun simplify(p: FloatArray, eps: Float): FloatArray {
        val n = p.size / 2
        if (n < 3) return p
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = ArrayList<IntArray>()
        stack.add(intArrayOf(0, n - 1))

        while (stack.isNotEmpty()) {
            val seg = stack.removeAt(stack.size - 1)
            val a = seg[0]
            val b = seg[1]
            if (b <= a + 1) continue
            val ax = p[2 * a]
            val ay = p[2 * a + 1]
            val bx = p[2 * b]
            val by = p[2 * b + 1]
            val dx = bx - ax
            val dy = by - ay
            val len = hypot(dx, dy)
            var far = -1
            var fd = eps
            for (i in a + 1 until b) {
                val d = if (len < 1e-6f) hypot(p[2 * i] - ax, p[2 * i + 1] - ay)
                else abs(dy * (p[2 * i] - ax) - dx * (p[2 * i + 1] - ay)) / len
                if (d > fd) {
                    fd = d
                    far = i
                }
            }
            if (far >= 0) {
                keep[far] = true
                stack.add(intArrayOf(a, far))
                stack.add(intArrayOf(far, b))
            }
        }

        var cnt = 0
        for (i in 0 until n) if (keep[i]) cnt++
        val out = FloatArray(cnt * 2)
        var q = 0
        for (i in 0 until n) {
            if (keep[i]) {
                out[q++] = p[2 * i]
                out[q++] = p[2 * i + 1]
            }
        }
        return out
    }

    /** Bo tròn góc một vòng (cắt góc 1/4 - 3/4), giữ nguyên hai đầu. */
    private fun chaikin(p: FloatArray): FloatArray {
        val n = p.size / 2
        if (n < 3) return p
        val out = ArrayList<Float>(p.size * 2)
        out.add(p[0])
        out.add(p[1])
        for (i in 0 until n - 1) {
            val x0 = p[2 * i]
            val y0 = p[2 * i + 1]
            val x1 = p[2 * i + 2]
            val y1 = p[2 * i + 3]
            if (i > 0) {
                out.add(0.75f * x0 + 0.25f * x1)
                out.add(0.75f * y0 + 0.25f * y1)
            }
            if (i < n - 2) {
                out.add(0.25f * x0 + 0.75f * x1)
                out.add(0.25f * y0 + 0.75f * y1)
            }
        }
        out.add(p[2 * n - 2])
        out.add(p[2 * n - 1])
        return out.toFloatArray()
    }

    /** Xếp các nét theo điểm đầu gần nhất với điểm cuối nét trước (đảo chiều nét nếu đầu kia gần hơn). */
    private fun order(lines: List<ImagePlanner.Line>): List<ImagePlanner.Line> {
        if (lines.size < 3) return lines
        val left = ArrayList(lines)
        val out = ArrayList<ImagePlanner.Line>(lines.size)

        // Bắt đầu từ nét có điểm đầu cao nhất (y nhỏ nhất).
        var startIdx = 0
        for (i in left.indices) if (left[i].xy[1] < left[startIdx].xy[1]) startIdx = i
        var cur = left.removeAt(startIdx)
        out.add(cur)

        while (left.isNotEmpty()) {
            val ex = cur.xy[cur.xy.size - 2]
            val ey = cur.xy[cur.xy.size - 1]
            var bi = 0
            var bd = Float.MAX_VALUE
            var rev = false
            for (i in left.indices) {
                val l = left[i].xy
                val d0 = sq(l[0] - ex) + sq(l[1] - ey)
                val d1 = sq(l[l.size - 2] - ex) + sq(l[l.size - 1] - ey)
                val d = min(d0, d1)
                if (d < bd) {
                    bd = d
                    bi = i
                    rev = d1 < d0
                }
            }
            var next = left.removeAt(bi)
            if (rev) next = ImagePlanner.Line(reverse(next.xy))
            out.add(next)
            cur = next
        }
        return out
    }

    private fun sq(v: Float) = v * v

    private fun reverse(p: FloatArray): FloatArray {
        val n = p.size / 2
        val o = FloatArray(p.size)
        for (i in 0 until n) {
            o[2 * i] = p[2 * (n - 1 - i)]
            o[2 * i + 1] = p[2 * (n - 1 - i) + 1]
        }
        return o
    }
}
