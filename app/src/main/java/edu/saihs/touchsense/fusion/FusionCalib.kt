package edu.saihs.touchsense.fusion

import kotlin.math.PI
import kotlin.math.tan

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
        val fx get() = (ZONES / 2) / tan(fovXDeg * PI / 180 / 2)
        val fy get() = (ZONES / 2) / tan(fovYDeg * PI / 180 / 2)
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
            read(MiniJson.parse(json))
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: RuntimeException) {   // a missing field or a wrong type
            throw IllegalArgumentException("not a calibration file: ${e.message}", e)
        }

        @Suppress("UNCHECKED_CAST")
        private fun read(root: Any?): FusionCalib {
            val d = root as Map<String, Any?>
            require(d["version"] == VERSION.toDouble()) { "calibration version ${d["version"]}, this app reads $VERSION" }
            fun obj(m: Map<String, Any?>, key: String) = m.getValue(key) as Map<String, Any?>
            fun num(m: Map<String, Any?>, key: String) = m.getValue(key) as Double
            fun list(m: Map<String, Any?>, key: String, size: Int) =
                (m.getValue(key) as List<Any?>).map { it as Double }.toDoubleArray().also { require(it.size == size) { "$key needs $size numbers" } }
            fun matrix(m: Map<String, Any?>) = (m.getValue("R") as List<Any?>).flatMap { row -> (row as List<Any?>).map { it as Double } }
                .toDoubleArray().also { require(it.size == 9) { "R needs 3x3 numbers" } }
            fun flag(m: Map<String, Any?>, key: String) = m[key] as? Boolean ?: false

            val c = obj(d, "camera")
            val t = obj(d, "tof")
            val h = obj(d, "thermal")
            val model = h.getValue("model") as String
            require(model == "equidistant" || model == "pinhole") { "unknown thermal projection $model" }
            val size = list(c, "size", 2)
            val fov = list(t, "fov_deg", 2)
            return FusionCalib(
                Camera(size[0].toInt(), size[1].toInt(), num(c, "fx"), num(c, "fy"), num(c, "cx"), num(c, "cy"), list(c, "dist", 5), flag(c, "nominal")),
                Tof(fov[0], fov[1], t.getValue("radial") as Boolean, matrix(t), list(t, "t_mm", 3), flag(t, "nominal")),
                Thermal(model == "equidistant", num(h, "fx"), num(h, "fy"), num(h, "cx"), num(h, "cy"), matrix(h), list(h, "t_mm", 3), flag(h, "nominal")),
                (d["latency_s"] as? Map<String, Any?>).orEmpty().mapValues { it.value as Double },
            )
        }
    }
}

/** Just enough JSON for the calibration file: objects are maps, arrays are lists, every number is a Double. */
internal object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val value = p.value()
        p.space()
        require(p.at == text.length) { "text after the end at ${p.at}" }
        return value
    }

    private class Parser(val s: String) {
        var at = 0

        fun space() { while (at < s.length && s[at].isWhitespace()) at++ }

        private fun take(c: Char) {
            space()
            require(at < s.length && s[at] == c) { "expected '$c' at $at" }
            at++
        }

        fun value(): Any? {
            space()
            require(at < s.length) { "ends too early" }
            return when (val c = s[at]) {
                '{' -> {
                    at++
                    val out = LinkedHashMap<String, Any?>()
                    space()
                    if (s[at] == '}') { at++; return out }
                    do {
                        space()
                        val key = string()
                        take(':')
                        out[key] = value()
                        space()
                    } while (s[at++] == ',')
                    require(s[at - 1] == '}') { "expected '}' at ${at - 1}" }
                    out
                }
                '[' -> {
                    at++
                    val out = ArrayList<Any?>()
                    space()
                    if (s[at] == ']') { at++; return out }
                    do {
                        out.add(value())
                        space()
                    } while (s[at++] == ',')
                    require(s[at - 1] == ']') { "expected ']' at ${at - 1}" }
                    out
                }
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> {
                    val start = at
                    while (at < s.length && (s[at].isDigit() || s[at] in "+-.eE")) at++
                    require(at > start) { "unexpected '$c' at $start" }
                    s.substring(start, at).toDouble()
                }
            }
        }

        private fun word(w: String, value: Any?): Any? {
            require(s.startsWith(w, at)) { "unexpected text at $at" }
            at += w.length
            return value
        }

        private fun string(): String {
            require(s[at] == '"') { "expected a string at $at" }
            val out = StringBuilder()
            at++
            while (s[at] != '"') {
                var c = s[at++]
                if (c == '\\') {
                    c = when (val e = s[at++]) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        'b' -> '\b'
                        'f' -> '\u000C'
                        'u' -> s.substring(at, at + 4).toInt(16).toChar().also { at += 4 }
                        else -> e
                    }
                }
                out.append(c)
            }
            at++
            return out.toString()
        }
    }
}
