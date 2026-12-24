package edu.saihs.touchsense.fusion

import kotlin.math.PI
import kotlin.math.tan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Where the three sensors sit and how they project. The file is the one the PC tools write
 * (tools/pc_vision/fusion/calib.py, version 1): a change of fields has to be made on both sides.
 *
 * Camera frame C: origin at the camera, x right, y down, z forward, in mm. A sensor S (distance or thermal)
 * maps into it as P_C = R · P_S + t. Image coordinates are array indexes: the centre of column c, row r is (c, r).
 * `nominal` marks values that come from the CAD model and the data sheets, not from a calibration.
 */
class FusionCalib(val camera: Camera, val tof: Tof, val thermal: Thermal, val latencyS: Map<String, Double>) {
    /** Pinhole with OpenCV's distortion coefficients (k1, k2, p1, p2, k3). */
    class Camera(
        val width: Int, val height: Int, val fx: Double, val fy: Double, val cx: Double, val cy: Double,
        val dist: DoubleArray, val nominal: Boolean,
    ) {
        val distorted get() = dist.any { it != 0.0 }

        /** fx, fy, cx, cy for a picture of another size. */
        fun intrinsics(w: Int, h: Int): DoubleArray {
            val sx = w.toDouble() / width
            val sy = h.toDouble() / height
            return doubleArrayOf(fx * sx, fy * sy, (cx + 0.5) * sx - 0.5, (cy + 0.5) * sy - 0.5)
        }
    }

    /** Pinhole, 8x8 zones, principal point in the middle. [radial]: the readings are distances along the ray, not Z. */
    class Tof(val fovXDeg: Double, val fovYDeg: Double, val radial: Boolean, val r: DoubleArray, val t: DoubleArray, val nominal: Boolean) {
        val fx = (ZONES / 2) / tan(fovXDeg * PI / 180 / 2)
        val fy = (ZONES / 2) / tan(fovYDeg * PI / 180 / 2)
        val cx get() = (ZONES - 1) / 2.0
        val cy get() = (ZONES - 1) / 2.0
    }

    /** [equidistant]: the angle from the axis grows evenly over the pixels (fx, fy in pixels per radian); else pinhole. */
    class Thermal(
        val equidistant: Boolean, val fx: Double, val fy: Double, val cx: Double, val cy: Double,
        val r: DoubleArray, val t: DoubleArray, val nominal: Boolean,
    )

    /** Some part was never calibrated on the real glove. */
    val nominal get() = camera.nominal || tof.nominal || thermal.nominal

    /** Seconds from taking a sample to its arrival here. */
    fun latency(kind: String) = latencyS[kind] ?: 0.0

    companion object {
        const val VERSION = 1
        const val ZONES = 8
        const val THERMAL_W = 32
        const val THERMAL_H = 24

        /** Throws IllegalArgumentException for another version or a file that does not fit. */
        fun parse(json: String): FusionCalib = try {
            read(Json.parseToJsonElement(json).jsonObject)
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: RuntimeException) {   // a missing field or a wrong type
            throw IllegalArgumentException("not a calibration file: ${e.message}", e)
        }

        private fun read(d: JsonObject): FusionCalib {
            val version = (d["version"] as? JsonPrimitive)?.intOrNull
            require(version == VERSION) { "calibration version $version, this app reads $VERSION" }
            fun number(e: JsonElement) = e.jsonPrimitive.double.also { require(it.isFinite()) { "$it where a number belongs" } }
            fun num(m: JsonObject, key: String) = number(m.getValue(key))
            fun list(m: JsonObject, key: String, size: Int) =
                m.getValue(key).jsonArray.map(::number).toDoubleArray().also { require(it.size == size) { "$key needs $size numbers" } }
            fun matrix(m: JsonObject) = m.getValue("R").jsonArray.flatMap { it.jsonArray }.map(::number).toDoubleArray()
                .also { require(it.size == 9) { "R needs 3x3 numbers" } }
            fun flag(m: JsonObject, key: String) = (m[key] as? JsonPrimitive)?.booleanOrNull ?: false

            val c = d.getValue("camera").jsonObject
            val t = d.getValue("tof").jsonObject
            val h = d.getValue("thermal").jsonObject
            val model = h.getValue("model").jsonPrimitive.content
            require(model == "equidistant" || model == "pinhole") { "unknown thermal projection $model" }
            val size = list(c, "size", 2)
            val fov = list(t, "fov_deg", 2)
            return FusionCalib(
                Camera(size[0].toInt(), size[1].toInt(), num(c, "fx"), num(c, "fy"), num(c, "cx"), num(c, "cy"), list(c, "dist", 5), flag(c, "nominal")),
                Tof(fov[0], fov[1], t.getValue("radial").jsonPrimitive.boolean, matrix(t), list(t, "t_mm", 3), flag(t, "nominal")),
                Thermal(model == "equidistant", num(h, "fx"), num(h, "fy"), num(h, "cx"), num(h, "cy"), matrix(h), list(h, "t_mm", 3), flag(h, "nominal")),
                (d["latency_s"] as? JsonObject).orEmpty().mapValues { number(it.value) },
            )
        }
    }
}
