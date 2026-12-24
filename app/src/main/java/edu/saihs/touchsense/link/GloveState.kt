package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction

/** The three independent feature switches (bits of STATUS `info_mode`). All are on after the glove starts. */
object Feature {
    const val SHARP = 0x01
    const val THERMAL = 0x02
    const val GRASP = 0x04
}

/** The glove's own state, 5 times a second (STATUS message). */
data class GloveStatus(
    val lifecycle: Int,
    val features: Int,                 // Feature bits
    val batteryPercent: Int?,          // null = unknown
    val batteryStage: Int,             // 0 = normal; the glove switches parts off step by step below 20 %
    val charging: Boolean,
    val pattern: Int,                  // what the motors are playing right now
    val streams: Int,                  // STREAM_ bits that are switched on
    val errors: Int,                   // ERR_ bits
    val firmware: String,
) {
    fun has(error: Int) = errors and error != 0

    companion object {
        const val PAT_DANGER = 0x20
        const val ERR_TOF = 0x01
        const val ERR_THERMAL = 0x02
        const val ERR_FUEL_GAUGE = 0x08
        const val ERR_OLED = 0x10
        /** No recognition result for half a second: the glove can't warn about sharp objects. */
        const val ERR_VISION_STALE = 0x80
        const val STREAM_TOF = 0x01
        const val STREAM_THERMAL = 0x02
        /** From this stage (below 20 %) the glove keeps its camera off. */
        const val STAGE_NO_CAMERA = 1
        /** From this stage (below 10 %) the glove keeps its thermal camera off. */
        const val STAGE_NO_THERMAL = 2
    }
}

/** The camera board (XIAO), which also runs the Wi-Fi link. */
data class CameraBoard(
    val cameraOk: Boolean,
    /** False when the sensor board (DevKit) stopped answering over the cable. */
    val sensorBoardAlive: Boolean,
    val firmware: String,
    /** Pictures it sends per second. */
    val fps: Int = 0,
    /** How strongly it receives the phone; null when it doesn't know. */
    val rssiDbm: Int? = null,
)

/** Everything known through the control connection, except the thermal image; empty while it is closed. */
data class LinkState(
    /** Connected, and the glove has sent something. */
    val open: Boolean = false,
    /** The glove speaks another protocol version: nothing it sends is used. */
    val incompatible: Boolean = false,
    val glove: GloveStatus? = null,
    val camera: CameraBoard? = null,
    /** The glove's settings by parameter id ([GloveProtocol] `P_...`); filled in just after connecting. */
    val params: Map<Int, Int> = emptyMap(),
    /** No thermal image for 2 seconds although the app asked for it. */
    val thermalLate: Boolean = false,
) {
    /** The glove switched its camera off to save the battery. */
    val cameraOff get() = glove != null && glove.batteryStage >= GloveStatus.STAGE_NO_CAMERA
    /** The glove switched its thermal camera off to save the battery. */
    val thermalOff get() = glove != null && glove.batteryStage >= GloveStatus.STAGE_NO_THERMAL
    /** The thermal camera does not work, so the glove can't warn about heat or cold. */
    val thermalBroken get() = !thermalOff && (thermalLate || glove?.has(GloveStatus.ERR_THERMAL) == true)
}

/** One 32x24 thermal image (°C x100, row-major) with the hottest and coldest spot in each half. */
class Heat(val frame: ShortArray, private val usable: BooleanArray? = null) {
    /** The image in °C, NaN where the camera has no reading. */
    fun celsius() = FloatArray(PIXELS) { if (usable?.get(it) == false) Float.NaN else frame[it] / 100f }

    val peakLeft: Int
    val peakRight: Int
    val coldLeft: Int
    val coldRight: Int

    init {
        // Like the firmware, skip the single hottest and coldest pixel: one bad pixel must not count.
        val hottest = frame.indices.maxBy { frame[it] }
        val coldest = frame.indices.minBy { frame[it] }
        val high = intArrayOf(Int.MIN_VALUE, Int.MIN_VALUE)
        val low = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE)
        for (i in frame.indices) {
            val v = frame[i].toInt()
            val half = if (i % WIDTH < WIDTH / 2) 0 else 1
            if (i != hottest) high[half] = maxOf(high[half], v)
            if (i != coldest) low[half] = minOf(low[half], v)
        }
        peakLeft = high[0]
        peakRight = high[1]
        coldLeft = low[0]
        coldRight = low[1]
    }

    val peak get() = maxOf(peakLeft, peakRight)
    val cold get() = minOf(coldLeft, coldRight)

    /** Pixels at or above [level] (°C x100) in the left and right half. */
    fun hotPixels(level: Int): Pair<Int, Int> {
        var left = 0
        var right = 0
        frame.forEachIndexed { i, v -> if (v >= level) { if (i % WIDTH < WIDTH / 2) left++ else right++ } }
        return left to right
    }

    companion object {
        const val WIDTH = 32
        const val PIXELS = 32 * 24
    }
}

/** The distance sensor's 8x8 zones in mm (row-major, 0 = nothing measured) and the nearest object. */
class Distance(val zones: IntArray, val nearestMm: Int?, val direction: Direction)

/** Finds the nearest object the way the firmware does (NavFilter in firmware/sensor/src/core/sense.cpp). */
class DistanceFilter {
    private val last = intArrayOf(NONE, NONE, NONE)
    private var at = 0
    private var direction = Direction.AHEAD

    fun next(zones: IntArray): Distance {
        val nearest = zones.filter { it > 0 }.minOrNull() ?: NONE
        last[at] = nearest
        at = (at + 1) % last.size
        if (nearest != NONE) {
            // The same object: everything up to 4 cm behind the nearest zone.
            val where = zones.indices.filter { zones[it] in 1..nearest + 40 }.map { it % WIDTH }.average() / (WIDTH - 1)
            // A little slack keeps it from jumping back and forth at the borders.
            direction = when {
                where < (if (direction == Direction.LEFT) 0.40 else 0.34) -> Direction.LEFT
                where > (if (direction == Direction.RIGHT) 0.60 else 0.66) -> Direction.RIGHT
                else -> Direction.AHEAD
            }
        }
        return Distance(zones, last.sorted()[1].takeIf { it != NONE }, direction)
    }

    companion object {
        const val WIDTH = 8
        const val ZONES = 64
        private const val NONE = 0xFFFF
    }
}
