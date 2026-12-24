package edu.saihs.touchsense.fusion

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The thermal image put onto the low-resolution camera picture by depth, with the check whether the thermal
 * camera sees each point at all (tools/pc_vision/fusion/thermal.py, sections 3.7 and 3.8 of ALGORITHM.md).
 */
internal object ThermalMap {
    private const val TW = FusionCalib.THERMAL_W
    private const val TH = FusionCalib.THERMAL_H
    private const val SUB = 2                    // the range image has 2x2 cells per thermal pixel
    private const val TOL_MM = 20f
    private const val MIX_RATIO = 1.3f
    private const val INF = Float.POSITIVE_INFINITY
    private const val UNMIX_RADIUS = 5
    /** The distances in mm where the depth code begins and ends. */
    const val CODE_NEAR_MM = 30f
    const val CODE_FAR_MM = 6000f
    private val CODES_PER_LN = codesPerLn(CODE_NEAR_MM, CODE_FAR_MM)

    /** Per low-resolution pixel. [temp]: NaN outside the thermal image. [mixed]: the thermal pixel may blend two surfaces. */
    class Result(val temp: FloatArray, val visible: BooleanArray, val inside: BooleanArray, val mixed: BooleanArray)

    /**
     * [inv]: 1/Z per pixel, 0 = unknown (taken as [farMm]). [xn], [yn]: the pixel's ray is (xn, yn, 1).
     * [motion]: rotation that takes a point of the camera frame now into the frame when the thermal image was
     * taken; null = none.
     *
     * P_C = Z · (xn, yn, 1), P_M = Rᵀ · (P_C − t), then the thermal projection and a bilinear sample.
     * Hidden: all points are drawn into a small range image as the thermal camera sees them, the nearest
     * kept per cell. A point farther than that by more than the tolerance is behind something. The tolerance
     * grows with the slope of the depth map, so a slanted surface does not hide itself.
     * Mixed: where that range image holds near and far within one thermal pixel around a cell (farthest /
     * nearest > 1.3), or borders a hole the camera sees but no point fell into.
     */
    fun register(
        th: FusionCalib.Thermal, frame: FloatArray, inv: FloatArray, xn: DoubleArray, yn: DoubleArray, w: Int, h: Int,
        motion: DoubleArray?, farMm: Float, tolRel: Double,
    ): Result {
        val size = w * h
        val temp = FloatArray(size)
        val inside = BooleanArray(size)
        val u = FloatArray(size)
        val v = FloatArray(size)
        val rho = FloatArray(size)
        val p = DoubleArray(3)
        val uv = DoubleArray(2)
        for (i in 0 until size) {
            val z = (if (inv[i] > 0) 1f / max(inv[i], 1e-9f) else farMm).toDouble()
            p[0] = xn[i % w] * z; p[1] = yn[i / w] * z; p[2] = z
            if (motion != null) Geometry.apply(motion, p[0], p[1], p[2], p)
            Geometry.applyTransposed(th.r, p[0] - th.t[0], p[1] - th.t[1], p[2] - th.t[2], p)
            Geometry.thermalProject(th, p[0], p[1], p[2], uv)
            inside[i] = uv[0] >= -0.5 && uv[0] <= TW - 0.5 && uv[1] >= -0.5 && uv[1] <= TH - 0.5
            u[i] = if (inside[i]) uv[0].toFloat() else 0f
            v[i] = if (inside[i]) uv[1].toFloat() else 0f
            rho[i] = sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]).toFloat()
            temp[i] = if (inside[i]) sample(frame, u[i], v[i]) else Float.NaN
        }
        val visible = inside.copyOf()
        val mixed = BooleanArray(size)
        if (inside.none { it }) return Result(temp, visible, inside, mixed)

        val rw = TW * SUB
        val rh = TH * SUB
        val cell = IntArray(size)
        val nearest = FloatArray(rw * rh) { INF }
        var r0 = rh; var r1 = -1; var c0 = rw; var c1 = -1
        for (i in 0 until size) {
            val cu = ((u[i] + 0.5f) * SUB).toInt().coerceIn(0, rw - 1)
            val cv = ((v[i] + 0.5f) * SUB).toInt().coerceIn(0, rh - 1)
            cell[i] = cv * rw + cu
            if (!inside[i]) continue
            if (rho[i] < nearest[cell[i]]) nearest[cell[i]] = rho[i]
            r0 = min(r0, cv); r1 = max(r1, cv); c0 = min(c0, cu); c1 = max(c1, cu)
        }
        val far = 1f / farMm
        val tolerance = (1.0 + tolRel).toFloat()
        for (i in 0 until size) {
            // Slope of the depth map: the relative change of 1/Z to the pixel on the left and the one above.
            val iz = if (inv[i] > 0) inv[i] else far
            val left = if (i % w == 0) iz else inv[i - 1].let { if (it > 0) it else far }
            val up = if (i < w) iz else inv[i - w].let { if (it > 0) it else far }
            val slope = min(0.5f, 2.5f * max(abs(iz - left), abs(iz - up)) / iz)
            visible[i] = inside[i] && rho[i] <= nearest[cell[i]] * (tolerance + slope) + TOL_MM
        }
        // One thermal pixel to every side. Cells inside the camera's view that no point fell into (background behind
        // something near) count as very far; single empty cells do not.
        val hole = BooleanArray(rw * rh)
        for (r in r0..r1) for (c in c0..c1) hole[r * rw + c] = nearest[r * rw + c] == INF
        val opened = window(window(hole, rw, rh, -1, 0) { a, b -> a && b }, rw, rh, -1, 0) { a, b -> a || b }
        val low = FloatArray(rw * rh)
        val high = FloatArray(rw * rh)
        for (r in 0 until rh) for (c in 0 until rw) {
            var lo = INF
            var hi = Float.NEGATIVE_INFINITY
            for (y in max(0, r - SUB)..min(rh - 1, r + SUB)) for (x in max(0, c - SUB)..min(rw - 1, c + SUB)) {
                val j = y * rw + x
                lo = min(lo, nearest[j])
                hi = max(hi, if (opened[j]) 1e9f else if (nearest[j] < INF) nearest[j] else 0f)
            }
            low[r * rw + c] = lo
            high[r * rw + c] = hi
        }
        for (i in 0 until size) mixed[i] = inside[i] && high[cell[i]] / MIX_RATIO > low[cell[i]]
        return Result(temp, visible, inside, mixed)
    }

    /** Combines every cell with the cells at offsets [from]..[to] in both directions; cells outside are left out. */
    private inline fun window(src: BooleanArray, w: Int, h: Int, from: Int, to: Int, combine: (Boolean, Boolean) -> Boolean): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var value = src[y * w + x]
            for (dy in from..to) for (dx in from..to) {
                val ny = y + dy
                val nx = x + dx
                if (ny in 0 until h && nx in 0 until w) value = combine(value, src[ny * w + nx])
            }
            out[y * w + x] = value
        }
        return out
    }

    /** Bilinear sample of the 32x24 image; the border pixels repeat outwards. */
    fun sample(frame: FloatArray, u: Float, v: Float): Float {
        val x = floor(u.toDouble())
        val y = floor(v.toDouble())
        val ax = u - x
        val ay = v - y
        val x0 = x.toInt().coerceIn(0, TW - 1)
        val x1 = (x.toInt() + 1).coerceIn(0, TW - 1)
        val y0 = y.toInt().coerceIn(0, TH - 1) * TW
        val y1 = (y.toInt() + 1).coerceIn(0, TH - 1) * TW
        return (frame[y0 + x0] * ((1 - ay) * (1 - ax)) + frame[y0 + x1] * ((1 - ay) * ax) +
            frame[y1 + x0] * (ay * (1 - ax)) + frame[y1 + x1] * (ay * ax)).toFloat()
    }

    /** Codes per unit of ln(distance) when 0 to 255 run from [nearMm] to [farMm]. */
    fun codesPerLn(nearMm: Float, farMm: Float) = 255.0 / ln(farMm.toDouble() / nearMm)

    /**
     * 1/Z as a code from 0 to 255 that is even in log distance, about 2 % a step, and begins at [nearMm];
     * 0 or unknown gives 255. The similarity of two depths is judged by the difference of their codes.
     */
    fun depthCode(inv: Float, nearMm: Float = CODE_NEAR_MM, codesPerLn: Double = CODES_PER_LN): Int {
        val code = ln((max(inv, 1e-9f) * nearMm).toDouble()).toFloat() * -codesPerLn
        return if (code <= 0) 0 else if (code >= 255) 255 else code.toInt()
    }

    /**
     * A thermal pixel that blends two surfaces takes the temperature of pixels nearby on the same surface that
     * do not: one joint bilateral filter over 11x11 low-resolution pixels (position σ = 2.5, plus brightness and
     * depth through [lutLum] and [lutDepth]). Returns the sums Σ weight · [tc] and Σ weight · [c].
     */
    fun unmix(tc: FloatArray, c: FloatArray, lum: ByteArray, code: IntArray, lutLum: FloatArray, lutDepth: FloatArray, w: Int, h: Int): Pair<FloatArray, FloatArray> {
        val r = UNMIX_RADIUS
        val sigma = r / 2.0
        val tap = DoubleArray(2 * r + 1) { kotlin.math.exp(-((it - r) * (it - r)).toDouble() / (2 * sigma * sigma)) }
        val sumT = FloatArray(w * h)
        val sumC = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val l = lum[i].toInt() and 0xFF
            var st = 0f
            var sc = 0f
            for (dy in -r..r) {
                val ny = y + dy
                if (ny < 0 || ny >= h) continue
                for (dx in -r..r) {
                    val nx = x + dx
                    if (nx < 0 || nx >= w) continue
                    val j = ny * w + nx
                    if (c[j] == 0f) continue
                    val weight = (tap[dy + r] * tap[dx + r]).toFloat() * lutLum[abs(l - (lum[j].toInt() and 0xFF))] * lutDepth[abs(code[i] - code[j])]
                    st += weight * tc[j]
                    sc += weight * c[j]
                }
            }
            sumT[i] = st
            sumC[i] = sc
        }
        return sumT to sumC
    }
}
