package edu.saihs.touchsense.fusion

import kotlin.math.abs
import kotlin.math.max

/** The median of the first [n] values, which are sorted. Of an even number it is the middle between the two in the middle. */
internal fun FloatArray.medianOfSorted(n: Int = size) = if (n % 2 == 1) this[n / 2] else (this[n / 2 - 1] + this[n / 2]) / 2f

/**
 * One Kalman filter per distance zone (state = distance). The glove sends no sigma, so the noise is a fixed model:
 * σ = max(4 mm, 1.5 % of the distance), and the distance may change by 150 mm a second. A reading more than
 * max(40 mm, 12 %) away from the estimate is another surface: the filter starts again, so edges stay sharp.
 */
internal class TofFilter(
    private val sigmaMm: Float = 4f, private val sigmaRel: Float = 0.015f, private val speedMmS: Double = 150.0,
    private val jumpMm: Float = 40f, private val jumpRel: Float = 0.12f,
) {
    private var x: FloatArray? = null
    private var p = FloatArray(N)
    private var t = 0.0

    /** Filtered Z per zone (NaN = unknown) and which zones were really measured. */
    class Zones(val z: FloatArray, val measured: BooleanArray)

    /** [zMm]: Z per zone, 0 = nothing measured. */
    fun update(zMm: FloatArray, time: Double): Zones {
        val old = x
        val now = FloatArray(N)
        val q = if (old == null) 0f else {
            val dt = (time - t).coerceIn(0.0, 1.0)
            ((speedMmS * dt) * (speedMmS * dt)).toFloat()
        }
        for (i in 0 until N) {
            val z = zMm[i]
            val sigma = max(sigmaMm, sigmaRel * z)
            val r = sigma * sigma
            if (old == null) {
                now[i] = if (z > 0) z else Float.NaN
                p[i] = r
                continue
            }
            val predicted = p[i] + q
            val reset = z > 0 && !(abs(z - old[i]) <= max(jumpMm, jumpRel * old[i]))   // also when there was no estimate
            val k = predicted / (predicted + r)
            p[i] = if (reset) r else (1 - k) * predicted
            // A zone that is empty now does not keep its old value.
            now[i] = if (!(z > 0)) Float.NaN else if (reset) z else old[i] + k * (z - old[i])
        }
        x = now
        t = time
        return fillInvalid(now)
    }

    private companion object {
        const val N = 64
        const val SIDE = 8

        /** An empty zone takes the median of its measured neighbours; with none it stays unknown. */
        fun fillInvalid(z: FloatArray): Zones {
            val bad = BooleanArray(N) { z[it].isNaN() }
            if (bad.none { it } || bad.all { it }) return Zones(z, BooleanArray(N) { !bad[it] })
            val out = z.copyOf()
            val around = FloatArray(8)
            for (i in 0 until N) {
                if (!bad[i]) continue
                var n = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val r = i / SIDE + dy
                    val c = i % SIDE + dx
                    if ((dy != 0 || dx != 0) && r in 0 until SIDE && c in 0 until SIDE && !bad[r * SIDE + c]) around[n++] = z[r * SIDE + c]
                }
                if (n == 0) continue
                around.sort(0, n)
                out[i] = around.medianOfSorted(n)
            }
            return Zones(out, BooleanArray(N) { !bad[it] })
        }
    }
}

/**
 * The thermal image for display: half new, half old. A pixel that changes by more than 2 °C takes the new
 * value at once, so a moving hot spot leaves no trail.
 */
internal class ThermalFilter(private val alpha: Float = 0.5f, private val resetC: Float = 2f) {
    private var smooth: FloatArray? = null

    /** [frame]: 32x24 in °C, NaN = unusable pixel. */
    fun update(frame: FloatArray): FloatArray {
        val raw = fillNaN(frame)
        val old = smooth
        val out = if (old == null || old.any { it.isNaN() }) raw else FloatArray(raw.size) { i ->
            if (abs(raw[i] - old[i]) > resetC) raw[i] else alpha * raw[i] + (1 - alpha) * old[i]
        }
        smooth = out
        return out
    }

    private companion object {
        /** Unusable pixels take the mean of their usable neighbours, up to 4 rings inwards; then the median of the image. */
        fun fillNaN(frame: FloatArray): FloatArray {
            if (frame.none { it.isNaN() }) return frame
            val w = FusionCalib.THERMAL_W
            val h = FusionCalib.THERMAL_H
            var out = frame.copyOf()
            repeat(4) {
                val next = out.copyOf()
                for (i in out.indices) {
                    if (!out[i].isNaN()) continue
                    var sum = 0f
                    var n = 0
                    for (dy in -1..1) for (dx in -1..1) {
                        val y = i / w + dy
                        val x = i % w + dx
                        if (y in 0 until h && x in 0 until w && !out[y * w + x].isNaN()) { sum += out[y * w + x]; n++ }
                    }
                    if (n > 0) next[i] = sum / n
                }
                out = next
            }
            val known = out.count { !it.isNaN() }
            if (known in 1 until out.size) {
                val median = out.sortedArray().medianOfSorted(known)     // NaN comes last
                for (i in out.indices) if (out[i].isNaN()) out[i] = median
            }
            return out
        }
    }
}
