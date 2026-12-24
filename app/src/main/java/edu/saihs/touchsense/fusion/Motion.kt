package edu.saihs.touchsense.fusion

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** How far the picture's content moved between two pictures, in pixels, and how sure that is (about 0-1). */
class Shift(val dx: Double, val dy: Double, val response: Double)

fun interface ShiftEstimator {
    /** The move since the picture given the last time (content going right = positive dx); null for the first one. */
    fun next(picture: FloatArray): Shift?
}

/**
 * Phase correlation, the method of OpenCV's phaseCorrelate: the phase of the cross-power spectrum of two
 * pictures, transformed back, has a peak at their shift; the weighted centre of the 5x5 values around the
 * peak gives it to a fraction of a pixel. The pictures are small (80x60), so a plain discrete Fourier
 * transform over rows and columns does it; a gyroscope would make this unnecessary.
 */
class PhaseCorrelation(private val w: Int, private val h: Int) : ShiftEstimator {
    private val window = DoubleArray(w * h).also {
        // Hann window (OpenCV's createHanningWindow, which takes the square root of the product)
        for (y in 0 until h) for (x in 0 until w) {
            it[y * w + x] = sqrt(0.5 * (1 - cos(2 * PI * y / (h - 1))) * 0.5 * (1 - cos(2 * PI * x / (w - 1))))
        }
    }
    private val cosW = DoubleArray(w) { cos(2 * PI * it / w) }
    private val sinW = DoubleArray(w) { sin(2 * PI * it / w) }
    private val cosH = DoubleArray(h) { cos(2 * PI * it / h) }
    private val sinH = DoubleArray(h) { sin(2 * PI * it / h) }
    private var lastRe: DoubleArray? = null
    private var lastIm = DoubleArray(0)

    override fun next(picture: FloatArray): Shift? {
        val re = DoubleArray(w * h) { picture[it] * window[it] }
        val im = DoubleArray(w * h)
        transform(re, im, forward = true)
        val oldRe = lastRe
        val oldIm = lastIm
        lastRe = re
        lastIm = im
        if (oldRe == null) return null

        // old · conj(new) / |old · conj(new)|, then back
        val cr = DoubleArray(w * h)
        val ci = DoubleArray(w * h)
        for (i in cr.indices) {
            val pr = oldRe[i] * re[i] + oldIm[i] * im[i]
            val pi = oldIm[i] * re[i] - oldRe[i] * im[i]
            val size = hypot(pr, pi)
            if (size > 0) { cr[i] = pr / size; ci[i] = pi / size }
        }
        transform(cr, ci, forward = false)

        // The peak, with the origin moved to the middle of the picture
        fun at(x: Int, y: Int) = cr[((y + h / 2) % h) * w + (x + w / 2) % w]
        var px = 0
        var py = 0
        for (y in 0 until h) for (x in 0 until w) if (at(x, y) > at(px, py)) { px = x; py = y }
        var sum = 0.0
        var sx = 0.0
        var sy = 0.0
        for (y in maxOf(py - 2, 0)..minOf(py + 2, h - 1)) for (x in maxOf(px - 2, 0)..minOf(px + 2, w - 1)) {
            val v = at(x, y)
            sx += x * v
            sy += y * v
            sum += v
        }
        val total = sum + Math.ulp(1.0)
        return Shift(w / 2.0 - sx / total, h / 2.0 - sy / total, sum / (w * h))
    }

    /** Fourier transform of the rows, then of the columns, in place; the way back is not divided by the size. */
    private fun transform(re: DoubleArray, im: DoubleArray, forward: Boolean) {
        val sign = if (forward) -1.0 else 1.0
        val lineRe = DoubleArray(maxOf(w, h))
        val lineIm = DoubleArray(maxOf(w, h))
        fun line(start: Int, step: Int, n: Int, cosT: DoubleArray, sinT: DoubleArray) {
            for (k in 0 until n) {
                var sr = 0.0
                var si = 0.0
                var turn = 0
                for (j in 0 until n) {
                    val c = cosT[turn]
                    val s = sign * sinT[turn]
                    val a = re[start + j * step]
                    val b = im[start + j * step]
                    sr += a * c - b * s
                    si += a * s + b * c
                    turn += k
                    if (turn >= n) turn -= n
                }
                lineRe[k] = sr
                lineIm[k] = si
            }
            for (k in 0 until n) { re[start + k * step] = lineRe[k]; im[start + k * step] = lineIm[k] }
        }
        for (y in 0 until h) line(y * w, 1, w, cosW, sinW)
        for (x in 0 until w) line(x, w, h, cosH, sinH)
    }
}

/**
 * The camera's turning over time, summed up from the shifts between pictures as if it turned on the spot:
 * yaw −= atan(dx / fx), pitch −= atan(dy / fy). Old distance and thermal samples are turned by what the
 * camera did since they were taken.
 */
internal class MotionTrack(private val fx: Double, private val fy: Double) {
    private val times = ArrayDeque<Double>()
    private val yaws = ArrayDeque<Double>()
    private val pitches = ArrayDeque<Double>()

    /** A camera picture taken at [t] that moved by [shift] against the one before. */
    fun add(t: Double, shift: Shift?) {
        var yaw = 0.0
        var pitch = 0.0
        if (times.isNotEmpty() && t > times.last()) {
            yaw = yaws.last()
            pitch = pitches.last()
            // Noise of a camera at rest (about 0.05 pixel) must not add up.
            if (shift != null && shift.response > MIN_RESPONSE && hypot(shift.dx, shift.dy) > MIN_SHIFT) {
                yaw -= atan(shift.dx / fx)
                pitch -= atan(shift.dy / fy)
            }
        } else {
            clear()   // time went back: start again
        }
        if (times.size == KEPT) { times.removeFirst(); yaws.removeFirst(); pitches.removeFirst() }
        times.addLast(t); yaws.addLast(yaw); pitches.addLast(pitch)
    }

    private fun clear() { times.clear(); yaws.clear(); pitches.clear() }

    /** Yaw and pitch (radians) the camera turned from [then] to the newest picture. */
    fun turned(then: Double): Pair<Double, Double> {
        if (times.isEmpty()) return 0.0 to 0.0
        return yaws.last() - at(yaws, then) to pitches.last() - at(pitches, then)
    }

    /** Linear between the pictures, the first or last value outside them. */
    private fun at(values: ArrayDeque<Double>, t: Double): Double {
        if (t <= times.first()) return values.first()
        if (t >= times.last()) return values.last()
        var i = 0
        while (times[i + 1] <= t) i++
        val slope = (values[i + 1] - values[i]) / (times[i + 1] - times[i])
        return slope * (t - times[i]) + values[i]
    }

    private companion object {
        const val KEPT = 40
        const val MIN_RESPONSE = 0.05
        const val MIN_SHIFT = 0.1
    }
}
