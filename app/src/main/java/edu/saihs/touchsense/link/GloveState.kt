package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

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

/**
 * The distance sensor's 8x8 zones in mm (row-major, 0 = nothing measured), as the glove sent them, and the nearest
 * object without the table: how far it is, and on which side of the middle of the hand (not of the sensor).
 */
class Distance(val zones: IntArray, val nearestMm: Int?, val direction: Direction)

/**
 * Finds the nearest object and its side with the rule of the firmware: NavFilter and dropTable in
 * firmware/sensor/src/core/sense.cpp. The glove does not send its result, so change both together. Otherwise the app
 * names another side than the one that vibrates.
 */
class DistanceFilter {
    private val last = intArrayOf(NONE, NONE, NONE)
    private var at = 0
    private var direction = Direction.AHEAD
    /** The middle of the object in mm from the middle of the hand, smoothed, negative = left; null without an object. */
    private var middle: Float? = null

    fun next(zones: IntArray): Distance {
        val mm = withoutTable(zones)
        // Where the table meets the wall, zones of the lower half read nearer than anything that is there. So the upper
        // half decides, unless the lower half sees something much nearer (under 60 %).
        val upper = nearestIn(mm, 0 until HALF)
        val lower = nearestIn(mm, HALF until ZONES)
        val low = upper == NONE || lower < 0.6f * upper
        val nearest = if (low) lower else upper
        last[at] = nearest
        at = (at + 1) % last.size
        if (nearest == NONE) {
            middle = null
        } else {
            val own = sameObject(mm, ((if (low) HALF else 0) until ZONES).first { mm[it] == nearest })
            var sum = 0f
            for (i in own) sum += TOF_X_MM + mm[i] * ACROSS[i % WIDTH]
            val now = sum / own.size
            val x = middle?.let { it + 0.25f * (now - it) } ?: now
            middle = x
            // A little slack keeps it from jumping back and forth at the borders.
            direction = when {
                x < (if (direction == Direction.LEFT) SLACK_MM - SIDE_MM else -SIDE_MM) -> Direction.LEFT
                x > (if (direction == Direction.RIGHT) SIDE_MM - SLACK_MM else SIDE_MM) -> Direction.RIGHT
                else -> Direction.AHEAD
            }
        }
        return Distance(zones, last.sorted()[1].takeIf { it != NONE }, direction)
    }

    private fun nearestIn(mm: IntArray, zones: IntRange) = zones.minOf { if (mm[it] == 0) NONE else mm[it] }

    /**
     * The zones of one object: connected to [nearest] side by side and at most 2 cm nearer or farther. A wall close behind
     * the object is not connected, and zones on its edge, which also see what is behind it, are too far away.
     */
    private fun sameObject(mm: IntArray, nearest: Int): List<Int> {
        val own = BooleanArray(ZONES)
        fun add(i: Int) {
            if (own[i] || mm[i] == 0 || abs(mm[i] - mm[nearest]) > 20) return
            own[i] = true
            if (i % WIDTH > 0) add(i - 1)
            if (i % WIDTH < WIDTH - 1) add(i + 1)
            if (i >= WIDTH) add(i - WIDTH)
            if (i < ZONES - WIDTH) add(i + WIDTH)
        }
        add(nearest)
        return own.indices.filter { own[it] }
    }

    /**
     * A copy in which the table is 0: when rows 5 and 6 (from 0) form a plane that stretches away from the hand, every
     * zone on or below that plane. Walls, boxes and a palm stay.
     */
    private fun withoutTable(zones: IntArray): IntArray {
        val mm = zones.copyOf()
        // The lowest row easily sees the edge of the window: it only counts where the row above sees the same.
        val alone = (0 until WIDTH).filter { x ->
            (maxOf(x - 1, 0)..minOf(x + 1, WIDTH - 1)).none { mm[48 + it] != 0 && abs(mm[48 + it] - mm[56 + x]) <= 40 }
        }
        for (x in alone) mm[56 + x] = 0

        var use = (40 until 56).filter { mm[it] in 1 until REACH_MM }
        var plane = FloatArray(3)
        repeat(3) {
            if (use.size < 10) return mm
            plane = fitPlane(mm, use) ?: return mm
            // Again without the zones that are more than 12 % off the plane.
            use = (40 until 56).filter {
                val q = 1f / mm[it]
                mm[it] in 1 until REACH_MM && abs(plane[0] * SLOPE[it % WIDTH * 2] + plane[1] * SLOPE[it / WIDTH * 2] + plane[2] - q) < 0.12f * q
            }
        }
        if (use.size < 10) return mm
        val (a, b, c) = plane
        if (b < 0.75f * sqrt(a * a + b * b + c * c)) return mm
        for (i in mm.indices) {
            val q = a * SLOPE[i % WIDTH * 2] + b * SLOPE[i / WIDTH * 2 + 1] + c      // the lower edge of the zone, where the table is nearest
            if (mm[i] != 0 && q > 0 && 1f / mm[i] <= q * 1.1f) mm[i] = 0
        }
        return mm
    }

    /** 1/distance is linear in the slopes of the rays: a * x + b * y + c. Least squares; null without a solution. */
    private fun fitPlane(mm: IntArray, use: List<Int>): FloatArray? {
        val m = Array(3) { FloatArray(4) }
        for (i in use) {
            val v = floatArrayOf(SLOPE[i % WIDTH * 2], SLOPE[i / WIDTH * 2], 1f, 1f / mm[i])
            for (r in 0..2) for (c in 0..3) m[r][c] += v[r] * v[c]
        }
        for (k in 0..2) {
            var best = k
            for (r in k + 1..2) if (abs(m[r][k]) > abs(m[best][k])) best = r
            if (abs(m[best][k]) < 1e-6f) return null
            val swap = m[k]
            m[k] = m[best]
            m[best] = swap
            for (r in 0..2) {
                if (r == k) continue
                val f = m[r][k] / m[k][k]
                for (c in k..3) m[r][c] -= f * m[k][c]
            }
        }
        return FloatArray(3) { m[it][3] / m[it][it] }
    }

    companion object {
        const val WIDTH = 8
        const val ZONES = 64
        /** The first zone of the lower half. */
        private const val HALF = ZONES / 2
        private const val NONE = 0xFFFF
        /** NAV_MAX_MM: the range of grasp assistance. */
        private const val REACH_MM = 800
        /**
         * Where the sensor sits, from the middle of the hand, and how far it is turned (negative = left). The firmware calls
         * the angle provisional: when TOF_YAW_DEG changes in sense.h, change it here, too.
         */
        private const val TOF_X_MM = -36f
        private const val TOF_YAW_DEG = -1f
        /** An object counts as left or right when its middle is farther than this from the middle of the hand. */
        private const val SIDE_MM = 35f
        private const val SLACK_MM = 8f
        /** One zone is 5.625 degrees wide. */
        private const val ZONE_RAD = 0.0981748f
        /** The slope of the ray through every half zone, from the middle of zone 0 to the outer edge of zone 7. */
        private val SLOPE = FloatArray(16) { tan((it * 0.5f - 3.5f) * ZONE_RAD) }
        /** The slope of the ray through the middle of every column, with the turn of the sensor. */
        private val ACROSS = FloatArray(WIDTH) { tan((it - 3.5f) * ZONE_RAD + TOF_YAW_DEG * 0.0174533f) }
    }
}
