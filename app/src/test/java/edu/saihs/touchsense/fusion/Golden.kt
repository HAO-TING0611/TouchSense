package edu.saihs.touchsense.fusion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * One scenario of the PC version's test data (src/test/resources/fusion, written by
 * tools/pc_vision/fusion/export_golden.py; the file format is described there): the sensor data it was
 * given, its intermediate and final results, and the ground truth of the synthetic scene.
 */
internal class Golden(val name: String) {
    private val bytes = HashMap<String, ByteArray>()
    private val ints = HashMap<String, IntArray>()
    private val floats = HashMap<String, FloatArray>()
    private val doubles = HashMap<String, DoubleArray>()

    init {
        val stream = checkNotNull(javaClass.getResourceAsStream("/fusion/$name.bin.gz")) { "no test data for $name" }
        val data = ByteBuffer.wrap(GZIPInputStream(stream).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        check(data.int == 0x31475354) { "not a TSG1 file" }
        repeat(data.int) {
            val key = ByteArray(data.short.toInt() and 0xFFFF).also { data.get(it) }.toString(Charsets.UTF_8)
            val type = data.get().toInt()
            val n = IntArray(data.get().toInt()) { data.int }.fold(1) { a, b -> a * b }      // its shape
            when (type) {
                0 -> bytes[key] = ByteArray(n).also { data.get(it) }
                1 -> ints[key] = IntArray(n) { data.short.toInt() }
                2 -> ints[key] = IntArray(n) { data.short.toInt() and 0xFFFF }
                3 -> ints[key] = IntArray(n) { data.int }
                4 -> floats[key] = FloatArray(n) { data.float }
                5 -> doubles[key] = DoubleArray(n) { data.double }
                else -> error("type $type of $key")
            }
        }
    }

    val meta = Json.parseToJsonElement(bytes.getValue("meta").toString(Charsets.UTF_8)).jsonObject

    fun bytes(key: String) = bytes.getValue(key)
    fun ints(key: String) = ints.getValue(key)
    fun floats(key: String) = floats.getValue(key)
    fun doubles(key: String) = doubles.getValue(key)
    fun flags(key: String) = bytes(key).let { b -> BooleanArray(b.size) { b[it].toInt() != 0 } }

    /** Thermal image [i] in °C, NaN where the camera has no reading, as the app gets it from the glove. */
    fun thermal(i: Int): FloatArray {
        val c100 = ints("thermal_c100")
        return FloatArray(768) { c100[i * 768 + it].let { c -> if (c == -32768) Float.NaN else c / 100f } }
    }

    val calib = FusionCalib.parse(meta.getValue("calib").toString())
    val width = meta.getValue("size").jsonArray[0].jsonPrimitive.int
    val height = meta.getValue("size").jsonArray[1].jsonPrimitive.int
    val moving = meta.getValue("moving").jsonPrimitive.boolean
    val hot = meta.getValue("hot").jsonPrimitive.int
    val temps = meta.getValue("temps").jsonArray.map { it.jsonPrimitive.double.toFloat() }
    val ambientTrue = meta.getValue("ambient_true").jsonPrimitive.double.toFloat()

    /** The camera pictures the PC version was judged on. */
    val frames: List<FrameInfo> = meta.getValue("frames").jsonArray.mapIndexed { i, frame ->
        val f = frame.jsonObject
        fun value(key: String) = f.getValue(key).jsonPrimitive
        fun numbers(key: String) = (f[key] as? JsonObject)?.mapValues { it.value.jsonPrimitive.doubleOrNull }
        FrameInfo(i, value("rgb").int, value("full").boolean, value("guide_crc").long, numbers("pc")!!, numbers("pc_raw"), numbers("pc_no_motion"))
    }

    class FrameInfo(
        /** Index into the ground truth. */
        val truth: Int,
        /** Which camera picture, counted from 0. */
        val rgb: Int,
        /** The full-resolution results of the PC version are in the file. */
        val full: Boolean,
        val guideCrc: Long,
        /** The PC version's numbers: defaults, "depth only" (static scenes), without motion compensation (moving scenes). */
        val pc: Map<String, Double?>, val pcRaw: Map<String, Double?>?, val pcNoMotion: Map<String, Double?>?,
    )

    /** The shifts between pictures as the PC version measured them inside its pipeline (null for the first picture). */
    fun shifts(): List<Shift?> = meta.getValue("shifts").jsonArray.map { s ->
        (s as? JsonArray)?.map { it.jsonPrimitive.double }?.let { (dx, dy, response) -> Shift(dx, dy, response) }
    }

    /** Feeds the scenario to a [Fusion] in the order the data arrived; [frames] are its results by camera picture. */
    inner class Replay(options: FusionOptions = FusionOptions()) {
        val fusion = Fusion(calib, width, height, options)
        val frames = HashMap<Int, FusionFrame>()

        init {
            val kind = bytes("ev_kind")
            val time = doubles("ev_t")
            val index = ints("ev_index")
            val gray = bytes("gray")
            val grayOf = ints("gray_of")
            val lum = bytes("lum_low_all")
            val tof = ints("tof")
            val cells = fusion.lowW * fusion.lowH
            for (e in kind.indices) {
                val i = index[e]
                when (kind[e].toInt()) {
                    0 -> if (grayOf[i] < 0) fusion.follow(lum.copyOfRange(i * cells, (i + 1) * cells), time[e]) else {
                        frames[i] = fusion.render(gray.copyOfRange(grayOf[i] * width * height, (grayOf[i] + 1) * width * height), time[e])
                    }
                    1 -> fusion.pushTof(tof.copyOfRange(i * 64, (i + 1) * 64), time[e])
                    else -> fusion.pushThermal(thermal(i), time[e])
                }
            }
        }
    }

    /** A fused picture at full resolution, computed pixel by pixel with [FusionShade]. */
    class Full(val frame: FusionFrame) {
        val inv = FloatArray(frame.width * frame.height)
        val temp = FloatArray(frame.width * frame.height)
        val hidden = BooleanArray(frame.width * frame.height)

        init {
            val shade = FusionShade(frame)
            val p = FusionShade.Pixel()
            for (y in 0 until frame.height) for (x in 0 until frame.width) {
                shade.pixel(x, y, p)
                val i = y * frame.width + x
                inv[i] = p.inv; temp[i] = p.temp; hidden[i] = p.hidden
            }
        }

        /** Depth in mm; NaN = unknown. */
        fun depthMm(i: Int) = if (inv[i] > 1e-8f) 1f / inv[i] else Float.NaN
    }

    /** The measures of tools/pc_vision/fusion/evaluate.py, against the scene's ground truth. */
    class Scores(val centroidPx: Double, val centroidCells: Double, val depthMm: Double, val depthPct: Double, val falseHotPct: Double, val missedPct: Double, val peakC: Float)

    fun score(full: Full, info: FrameInfo): Scores {
        val n = width * height
        val obj = bytes("truth_obj")
        val z = ints("truth_z")
        val base = info.truth * n
        val f = full.frame
        val (fx, fy, cx, cy) = calib.camera.intrinsics(width, height)

        // Centre of the hot spot: the pixels warmer than halfway between the surroundings and the peak.
        var peak = Float.NEGATIVE_INFINITY
        for (t in full.temp) if (t > peak) peak = t
        var centroidPx = Double.POSITIVE_INFINITY
        if (f.hasThermal && peak - f.ambientC >= 2.0) {
            val level = (f.ambientC + 0.5 * (peak - f.ambientC)).toFloat()
            var sx = 0.0; var sy = 0.0; var count = 0; var tx = 0.0; var ty = 0.0; var truth = 0
            for (i in 0 until n) {
                if (full.temp[i] >= level) { sx += i % width; sy += i / width; count++ }
                if ((obj[base + i].toInt() and 0xFF) == hot) { tx += i % width; ty += i / width; truth++ }
            }
            if (count > 0 && truth > 0) centroidPx = hypot(sx / count - tx / truth, sy / count - ty / truth)
        }

        // Depth: where the true point lies inside the distance sensor's view.
        val tanX = tan(Math.toRadians(calib.tof.fovXDeg) / 2)
        val tanY = tan(Math.toRadians(calib.tof.fovYDeg) / 2)
        val p = DoubleArray(3)
        var errMm = 0.0; var errRel = 0.0; var seen = 0
        // Color: "full color" means 10 °C above the surroundings, "none" less than 3 °C above.
        var falseHot = 0; var missed = 0; var trueHot = 0
        for (i in 0 until n) {
            val zt = z[base + i]
            val depth = full.depthMm(i)
            if (zt > 0 && !depth.isNaN()) {
                val zf = zt.toFloat().toDouble()
                Geometry.applyTransposed(calib.tof.r, (i % width - cx) / fx * zf - calib.tof.t[0], (i / width - cy) / fy * zf - calib.tof.t[1], zf - calib.tof.t[2], p)
                if (abs(p[0] / p[2]) <= tanX && abs(p[1] / p[2]) <= tanY) {
                    val err = abs(depth - zt.toFloat())
                    errMm += err; errRel += err / zt.toFloat(); seen++
                }
            }
            val id = obj[base + i].toInt() and 0xFF
            val tTrue = if (id < temps.size) temps[id] else ambientTrue
            val t = full.temp[i]
            if (t >= ambientTrue + 10f && tTrue < ambientTrue + 3f) falseHot++
            if (tTrue >= ambientTrue + 10f) { trueHot++; if (!(t >= ambientTrue + 3f)) missed++ }
        }
        return Scores(
            centroidPx, Math.toDegrees(atan(centroidPx / fx)) / Geometry.CELL_DEG, errMm / seen, errRel / seen * 100,
            falseHot * 100.0 / n, missed * 100.0 / maxOf(1, trueHot), peak,
        )
    }
}
