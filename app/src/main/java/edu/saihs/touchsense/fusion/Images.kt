package edu.saihs.touchsense.fusion

import kotlin.math.floor

/**
 * The picture operations of the PC version, with OpenCV's rounding, so that both versions see the same numbers.
 * Pictures are one byte per pixel (0-255), row by row.
 */
internal object Images {
    /** Luminance of a color (0xRRGGBB, what is above that doesn't matter), as OpenCV's BGR2GRAY rounds it. */
    fun luma(rgb: Int) = ((rgb shr 16 and 0xFF) * 9798 + (rgb shr 8 and 0xFF) * 19235 + (rgb and 0xFF) * 3735 + 16384) shr 15

    fun gray(argb: IntArray, out: ByteArray) {
        for (i in argb.indices) out[i] = luma(argb[i]).toByte()
    }

    /**
     * Gaussian blur with σ = 1 pixel: OpenCV's 7-tap kernel in 1/256, mirrored at the borders. [rows]: room for one
     * number per pixel, which a caller with many pictures can use again.
     */
    fun blur(src: ByteArray, w: Int, h: Int, rows: IntArray): ByteArray {
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0
                for (k in -3..3) sum += KERNEL[k + 3] * (src[row + mirror(x + k, w)].toInt() and 0xFF)
                rows[row + x] = sum
            }
        }
        val out = ByteArray(w * h)
        val from = IntArray(KERNEL.size)     // where the rows begin that this one is made of
        for (y in 0 until h) {
            for (k in from.indices) from[k] = mirror(y + k - 3, h) * w
            for (x in 0 until w) {
                var sum = 0
                for (k in from.indices) sum += KERNEL[k] * rows[from[k] + x]
                out[y * w + x] = ((sum + 32768) shr 16).toByte()
            }
        }
        return out
    }

    private fun mirror(i: Int, n: Int) = if (i < 0) -i else if (i >= n) 2 * n - 2 - i else i

    /** Every [f] x [f] block becomes its average (OpenCV's INTER_AREA: halves round to the even number). */
    fun shrink(src: ByteArray, w: Int, h: Int, f: Int): ByteArray {
        val lw = w / f
        val lh = h / f
        val out = ByteArray(lw * lh)
        val area = f * f
        for (ly in 0 until lh) for (lx in 0 until lw) {
            var sum = 0
            for (y in ly * f until (ly + 1) * f) {
                val row = y * w
                for (x in lx * f until (lx + 1) * f) sum += src[row + x].toInt() and 0xFF
            }
            var q = sum / area
            val rest = 2 * (sum - q * area)
            if (rest > area || (rest == area && q and 1 == 1)) q++
            out[ly * lw + lx] = q.toByte()
        }
        return out
    }

    /** 3x3 median; the border pixels repeat outwards. */
    fun median3(src: ByteArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        val v = IntArray(9)
        for (y in 0 until h) for (x in 0 until w) {
            var n = 0
            for (dy in -1..1) {
                val row = (y + dy).coerceIn(0, h - 1) * w
                for (dx in -1..1) v[n++] = src[row + (x + dx).coerceIn(0, w - 1)].toInt() and 0xFF
            }
            v.sort()
            out[y * w + x] = v[4].toByte()
        }
        return out
    }

    /**
     * Takes the lens distortion out of a picture. Built once per size: for every pixel of the straight
     * picture, where it is in the camera's picture.
     */
    class Undistort(camera: FusionCalib.Camera, private val w: Int, private val h: Int) {
        private val u = FloatArray(w * h)
        private val v = FloatArray(w * h)

        init {
            val (fx, fy, cx, cy) = camera.intrinsics(w, h)
            val p = DoubleArray(2)
            for (y in 0 until h) for (x in 0 until w) {
                Geometry.distort(camera.dist, (x - cx) / fx, (y - cy) / fy, p)
                u[y * w + x] = (fx * p[0] + cx).toFloat()
                v[y * w + x] = (fy * p[1] + cy).toFloat()
            }
        }

        /** Bilinear; black outside the camera's picture. */
        fun apply(src: ByteArray): ByteArray {
            val out = ByteArray(w * h)
            for (i in out.indices) {
                val x0 = floor(u[i]).toInt()
                val y0 = floor(v[i]).toInt()
                val ax = u[i] - x0
                val ay = v[i] - y0
                val value = at(src, x0, y0) * (1 - ax) * (1 - ay) + at(src, x0 + 1, y0) * ax * (1 - ay) +
                    at(src, x0, y0 + 1) * (1 - ax) * ay + at(src, x0 + 1, y0 + 1) * ax * ay
                out[i] = (value + 0.5f).toInt().toByte()
            }
            return out
        }

        private fun at(src: ByteArray, x: Int, y: Int) = if (x < 0 || y < 0 || x >= w || y >= h) 0f else (src[y * w + x].toInt() and 0xFF).toFloat()
    }

    private val KERNEL = intArrayOf(1, 14, 62, 102, 62, 14, 1)
}
