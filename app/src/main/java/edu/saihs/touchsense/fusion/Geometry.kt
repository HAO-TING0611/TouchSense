package edu.saihs.touchsense.fusion

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Rays, projections and rotations of the three sensors. Matrices are 3x3, row-major; points are in mm. */
internal object Geometry {
    /** One thermal pixel up or down in degrees, the unit the results are judged in. One to the side is 75 / 24 = 3.125. */
    const val CELL_DEG = 110.0 / FusionCalib.THERMAL_W

    /**
     * R = Ry(yaw) · Rx(pitch), angles in radians. With x right, y down, z forward: a positive yaw turns
     * the axis to +x (looking right), a positive pitch turns it to +y (looking down).
     */
    fun rotation(yaw: Double, pitch: Double): DoubleArray {
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        return doubleArrayOf(
            cy, -(sy * sp), sy * cp,
            0.0, cp, sp,
            -sy, -(cy * sp), cy * cp,
        )
    }

    fun transposed(m: DoubleArray) = doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])

    /** out = m · (x, y, z). The three numbers can come from [out] itself. */
    fun apply(m: DoubleArray, x: Double, y: Double, z: Double, out: DoubleArray) {
        out[0] = m[0] * x + m[1] * y + m[2] * z
        out[1] = m[3] * x + m[4] * y + m[5] * z
        out[2] = m[6] * x + m[7] * y + m[8] * z
    }

    /** out = mᵀ · (x, y, z); they can come from [out] here too. */
    fun applyTransposed(m: DoubleArray, x: Double, y: Double, z: Double, out: DoubleArray) {
        out[0] = m[0] * x + m[3] * y + m[6] * z
        out[1] = m[1] * x + m[4] * y + m[7] * z
        out[2] = m[2] * x + m[5] * y + m[8] * z
    }

    /**
     * What the distance sensor measures as [z] mm in zone ([column], [row]), as a point in the camera's frame; result
     * in [out]. [motion]: rotation from the camera's frame at the time of the reading into the one now; null = none.
     */
    fun tofPoint(tof: FusionCalib.Tof, column: Double, row: Double, z: Double, motion: DoubleArray?, out: DoubleArray) {
        apply(tof.r, (column - tof.cx) / tof.fx * z, (row - tof.cy) / tof.fy * z, z, out)
        for (k in 0..2) out[k] += tof.t[k]
        if (motion != null) apply(motion, out[0], out[1], out[2], out)
    }

    /**
     * A point in the thermal camera's frame to its pixel coordinates (u, v) in [out]; NaN behind the sensor.
     * Equidistant: θ = atan2(√(X² + Y²), Z), u = cx + fx · θ · X / √(X² + Y²).
     */
    fun thermalProject(th: FusionCalib.Thermal, x: Double, y: Double, z: Double, out: DoubleArray) {
        val k = if (!th.equidistant) {
            if (z > 0) 1.0 / z else Double.NaN
        } else {
            val r = hypot(x, y)
            // θ / r goes to 1 / z on the axis
            if (!(z > 0 || r > 0)) Double.NaN else if (r > 1e-9 * kotlin.math.abs(z)) atan2(r, z) / r else 1.0 / z
        }
        out[0] = th.cx + th.fx * k * x
        out[1] = th.cy + th.fy * k * y
    }

    /** Where the lens really puts the ray (x, y, 1): OpenCV's model with k1, k2, p1, p2, k3. Result in [out]. */
    fun distort(dist: DoubleArray, x: Double, y: Double, out: DoubleArray) {
        val r2 = x * x + y * y
        val radial = 1 + r2 * (dist[0] + r2 * (dist[1] + r2 * dist[4]))
        out[0] = x * radial + 2 * dist[2] * x * y + dist[3] * (r2 + 2 * x * x)
        out[1] = y * radial + dist[2] * (r2 + 2 * y * y) + 2 * dist[3] * x * y
    }

    /** The inverse of [distort], step by step as OpenCV does it: the ray (x, y, 1) that the lens puts at ([xd], [yd]). */
    fun straighten(dist: DoubleArray, xd: Double, yd: Double, out: DoubleArray) {
        var x = xd
        var y = yd
        repeat(12) {
            val r2 = x * x + y * y
            val radial = 1 + r2 * (dist[0] + r2 * (dist[1] + r2 * dist[4]))
            val dx = 2 * dist[2] * x * y + dist[3] * (r2 + 2 * x * x)
            val dy = dist[2] * (r2 + 2 * y * y) + 2 * dist[3] * x * y
            x = (xd - dx) / radial
            y = (yd - dy) / radial
        }
        out[0] = x
        out[1] = y
    }
}
