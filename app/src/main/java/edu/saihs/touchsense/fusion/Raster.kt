package edu.saihs.touchsense.fusion

/**
 * Filling a convex polygon exactly as OpenCV's fillConvexPoly does (8-connected outline, coordinates with
 * fraction bits), and the convex hull of points. The PC version draws the distance zones with these; a pixel
 * on a zone border must fall on the same side here.
 */
internal object Raster {
    private const val XY_SHIFT = 16
    private const val XY_ONE = 1L shl XY_SHIFT

    /**
     * [xs], [ys]: the corners times 2^[shift], rounded. Sets every pixel of the polygon in [image]
     * ([w] x [h], row by row) to [value].
     */
    fun fillConvexPoly(image: FloatArray, w: Int, h: Int, xs: IntArray, ys: IntArray, n: Int, value: Float, shift: Int) {
        val delta = (1 shl shift) shr 1
        val up = XY_SHIFT - shift
        var xmin = xs[0].toLong()
        var xmax = xmin
        var ymin = ys[0].toLong()
        var ymax = ymin
        var imin = 0
        var px = xs[n - 1].toLong() shl up
        var py = ys[n - 1].toLong() shl up
        for (i in 0 until n) {
            if (ys[i] < ymin) { ymin = ys[i].toLong(); imin = i }
            ymax = maxOf(ymax, ys[i].toLong())
            xmax = maxOf(xmax, xs[i].toLong())
            xmin = minOf(xmin, xs[i].toLong())
            val qx = xs[i].toLong() shl up
            val qy = ys[i].toLong() shl up
            line(image, w, h, px, py, qx, qy, value)
            px = qx
            py = qy
        }
        xmin = (xmin + delta) shr shift
        xmax = (xmax + delta) shr shift
        ymin = (ymin + delta) shr shift
        ymax = (ymax + delta) shr shift
        if (n < 3 || xmax < 0 || ymax < 0 || xmin >= w || ymin >= h) return
        ymax = minOf(ymax, (h - 1).toLong())

        // Two edges walk down from the top corner, one on each side.
        val edgeIdx = intArrayOf(imin, imin)
        val edgeEnd = intArrayOf(ymin.toInt(), ymin.toInt())
        val edgeStep = intArrayOf(1, n - 1)
        val edgeX = longArrayOf(-XY_ONE, -XY_ONE)
        val edgeDx = longArrayOf(0, 0)
        var y = ymin.toInt()
        var edges = n
        do {
            for (i in 0..1) {
                if (y < edgeEnd[i]) continue
                var from = edgeIdx[i]
                var to = from + edgeStep[i]
                if (to >= n) to -= n
                while (edges-- > 0) {
                    val ty = ((ys[to] + delta) shr shift)
                    if (ty > y) {
                        val x0 = xs[from].toLong() shl up
                        val x1 = xs[to].toLong() shl up
                        edgeEnd[i] = ty
                        edgeDx[i] = ((x1 - x0) * 2 + (ty - y)) / (2 * (ty - y))
                        edgeX[i] = x0
                        edgeIdx[i] = to
                        break
                    }
                    from = to
                    to += edgeStep[i]
                    if (to >= n) to -= n
                }
            }
            if (edges < 0) break
            if (y >= 0) {
                val left = if (edgeX[0] > edgeX[1]) 1 else 0
                var x1 = ((edgeX[left] + (XY_ONE shr 1)) shr XY_SHIFT).toInt()
                var x2 = ((edgeX[1 - left] + (XY_ONE shr 1)) shr XY_SHIFT).toInt()
                if (x2 >= 0 && x1 < w) {
                    if (x1 < 0) x1 = 0
                    if (x2 >= w) x2 = w - 1
                    for (x in x1..x2) image[y * w + x] = value
                }
            }
            edgeX[0] += edgeDx[0]
            edgeX[1] += edgeDx[1]
        } while (++y <= ymax)
    }

    /** A line between two points in 1/65536 pixel (OpenCV's Line2), cut to the picture first. */
    private fun line(image: FloatArray, w: Int, h: Int, ax: Long, ay: Long, bx: Long, by: Long, value: Float) {
        var x1 = ax
        var y1 = ay
        var x2 = bx
        var y2 = by
        // Cut to the picture (OpenCV's clipLine).
        val right = (w.toLong() shl XY_SHIFT) - 1
        val bottom = (h.toLong() shl XY_SHIFT) - 1
        fun code(x: Long, y: Long) = (if (x < 0) 1 else 0) + (if (x > right) 2 else 0) + (if (y < 0) 4 else 0) + (if (y > bottom) 8 else 0)
        var c1 = code(x1, y1)
        var c2 = code(x2, y2)
        if (c1 and c2 == 0 && c1 or c2 != 0) {
            if (c1 and 12 != 0) {
                val a = if (c1 < 8) 0L else bottom
                x1 += ((a - y1).toDouble() * (x2 - x1) / (y2 - y1)).toLong()
                y1 = a
                c1 = code(x1, 0)
            }
            if (c2 and 12 != 0) {
                val a = if (c2 < 8) 0L else bottom
                x2 += ((a - y2).toDouble() * (x2 - x1) / (y2 - y1)).toLong()
                y2 = a
                c2 = code(x2, 0)
            }
            if (c1 and c2 == 0 && c1 or c2 != 0) {
                if (c1 != 0) {
                    val a = if (c1 == 1) 0L else right
                    y1 += ((a - x1).toDouble() * (y2 - y1) / (x2 - x1)).toLong()
                    x1 = a
                    c1 = 0
                }
                if (c2 != 0) {
                    val a = if (c2 == 1) 0L else right
                    y2 += ((a - x2).toDouble() * (y2 - y1) / (x2 - x1)).toLong()
                    x2 = a
                    c2 = 0
                }
            }
        }
        if (c1 or c2 != 0) return

        fun put(x: Long, y: Long) {
            if (x >= 0 && x < w && y >= 0 && y < h) image[(y * w + x).toInt()] = value
        }

        var dx = x2 - x1
        var dy = y2 - y1
        val wide = kotlin.math.abs(dx) > kotlin.math.abs(dy)
        // Always walk towards larger x (or y): swap the ends when it runs the other way.
        if (if (wide) dx < 0 else dy < 0) {
            x1 = x2.also { x2 = x1 }
            y1 = y2.also { y2 = y1 }
            dx = -dx
            dy = -dy
        }
        put((x2 + (XY_ONE shr 1)) shr XY_SHIFT, (y2 + (XY_ONE shr 1)) shr XY_SHIFT)
        x1 += XY_ONE shr 1
        y1 += XY_ONE shr 1
        if (wide) {
            val step = (dy shl XY_SHIFT) / (dx or 1)
            var x = x1 shr XY_SHIFT
            var count = ((x2 - (x1 - (XY_ONE shr 1))) shr XY_SHIFT)
            while (count-- >= 0) {
                put(x, y1 shr XY_SHIFT)
                x++
                y1 += step
            }
        } else {
            val step = (dx shl XY_SHIFT) / (dy or 1)
            var y = y1 shr XY_SHIFT
            var count = ((y2 - (y1 - (XY_ONE shr 1))) shr XY_SHIFT)
            while (count-- >= 0) {
                put(x1 shr XY_SHIFT, y)
                x1 += step
                y++
            }
        }
    }

    /**
     * Convex hull (monotone chain) of [n] points; points on an edge are left out. The differences are
     * taken in single precision and multiplied in double, as OpenCV does. Returns indexes into [xs], [ys].
     */
    fun convexHull(xs: FloatArray, ys: FloatArray, n: Int): IntArray {
        val order = (0 until n).sortedWith(compareBy<Int> { xs[it] }.thenBy { ys[it] })
        val unique = ArrayList<Int>(n)
        for (i in order) if (unique.isEmpty() || xs[i] != xs[unique.last()] || ys[i] != ys[unique.last()]) unique.add(i)
        if (unique.size < 3) return unique.toIntArray()
        fun cross(o: Int, a: Int, b: Int): Double {
            val ax = xs[a] - xs[o]
            val ay = ys[a] - ys[o]
            val bx = xs[b] - xs[o]
            val by = ys[b] - ys[o]
            return ax.toDouble() * by - ay.toDouble() * bx
        }
        fun half(points: List<Int>): ArrayList<Int> {
            val out = ArrayList<Int>()
            for (q in points) {
                while (out.size >= 2 && cross(out[out.size - 2], out[out.size - 1], q) <= 0) out.removeAt(out.size - 1)
                out.add(q)
            }
            out.removeAt(out.size - 1)
            return out
        }
        return (half(unique) + half(unique.reversed())).toIntArray()
    }
}
