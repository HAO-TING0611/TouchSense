package edu.saihs.touchsense.fusion

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan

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
    private val shapes = HashMap<String, IntArray>()

    init {
        val stream = checkNotNull(javaClass.getResourceAsStream("/fusion/$name.bin.gz")) { "no test data for $name" }
        val data = ByteBuffer.wrap(GZIPInputStream(stream).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        check(data.int == 0x31475354) { "not a TSG1 file" }
        repeat(data.int) {
            val key = ByteArray(data.short.toInt() and 0xFFFF).also { data.get(it) }.toString(Charsets.UTF_8)
            val type = data.get().toInt()
            val shape = IntArray(data.get().toInt()) { data.int }
            val n = shape.fold(1) { a, b -> a * b }
            shapes[key] = shape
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

    @Suppress("UNCHECKED_CAST")
    val meta = MiniJson.parse(bytes.getValue("meta").toString(Charsets.UTF_8)) as Map<String, Any?>

    fun has(key: String) = key in shapes
    fun bytes(key: String) = bytes.getValue(key)
    fun ints(key: String) = ints.getValue(key)
    fun floats(key: String) = floats.getValue(key)
    fun doubles(key: String) = doubles.getValue(key)
    fun flags(key: String) = bytes(key).let { b -> BooleanArray(b.size) { b[it].toInt() != 0 } }

    val calibJson: String get() = toJson(meta["calib"])
    val calib: FusionCalib = FusionCalib.parse(calibJson)
    val width = (meta["size"] as List<*>)[0].let { (it as Double).toInt() }
    val height = (meta["size"] as List<*>)[1].let { (it as Double).toInt() }
    val moving = meta["moving"] as Boolean
    val hot = (meta["hot"] as Double).toInt()
    val temps = (meta["temps"] as List<*>).map { (it as Double).toFloat() }
    val ambientTrue = (meta["ambient_true"] as Double).toFloat()

    /** The camera pictures the PC version was judged on. */
    @Suppress("UNCHECKED_CAST")
    val frames: List<FrameInfo> = (meta["frames"] as List<Map<String, Any?>>).mapIndexed { i, f ->
        fun numbers(key: String) = (f[key] as Map<String, Any?>?)?.mapValues { it.value as Double? }
        FrameInfo(i, (f["rgb"] as Double).toInt(), f["full"] as Boolean, (f["guide_crc"] as Double).toLong(), numbers("pc")!!, numbers("pc_raw"), numbers("pc_no_motion"))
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
    fun shifts(key: String = "shifts"): List<Shift?> = (meta[key] as List<*>).map { s -> (s as List<*>?)?.let { Shift(it[0] as Double, it[1] as Double, it[2] as Double) } }

    private fun toJson(v: Any?): String = when (v) {
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { "\"${it.key}\":${toJson(it.value)}" }
        is List<*> -> v.joinToString(",", "[", "]") { toJson(it) }
        is String -> "\"$v\""
        else -> v.toString()
    }

    /** Feeds the scenario to a [Fusion] in the order the data arrived; [frames] are its results by camera picture. */
    inner class Replay(options: FusionOptions = FusionOptions(), pcShifts: Boolean = true) {
        private val recorded = shifts().iterator()
        val fusion = Fusion(calib, width, height, options, if (pcShifts) ShiftEstimator { recorded.next() } else null)
        val frames = HashMap<Int, FusionFrame>()
        /** Milliseconds each [Fusion.render] took. */
        val renderMs = ArrayList<Double>()

        init {
            val kind = bytes("ev_kind")
            val time = doubles("ev_t")
            val index = ints("ev_index")
            val gray = bytes("gray")
            val grayOf = ints("gray_of")
            val lum = bytes("lum_low_all")
            val tof = ints("tof")
            val thermal = ints("thermal_c100")
            val cells = fusion.lowW * fusion.lowH
            for (e in kind.indices) {
                val i = index[e]
                when (kind[e].toInt()) {
                    0 -> if (grayOf[i] < 0) fusion.follow(lum.copyOfRange(i * cells, (i + 1) * cells), time[e]) else {
                        val picture = gray.copyOfRange(grayOf[i] * width * height, (grayOf[i] + 1) * width * height)
                        val start = System.nanoTime()
                        frames[i] = fusion.render(picture, time[e])
                        renderMs.add((System.nanoTime() - start) / 1e6)
                    }
                    1 -> fusion.pushTof(tof.copyOfRange(i * 64, (i + 1) * 64), time[e])
                    else -> fusion.pushThermal(FloatArray(768) { thermal[i * 768 + it].let { c -> if (c == -32768) Float.NaN else c / 100f } }, time[e])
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
