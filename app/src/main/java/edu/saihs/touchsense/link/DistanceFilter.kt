package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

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
    /** How far beside the middle of the hand the object is ([offCenter]), smoothed; null without an object. */
    private var beside: Float? = null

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
            beside = null
        } else {
            val own = sameObject(mm, ((if (low) HALF else 0) until ZONES).first { mm[it] == nearest })
            fun place(zone: Int) = TOF_X_MM + mm[zone] * ACROSS[zone % WIDTH]
            // Below a bottle a row of the table may be just as far away. It must not make the bottle as wide as the table.
            val ends = own.filter { low || it < HALF }.map(::place)
            val now = offCenter(own.map(::place).sum() / own.size, ends.min(), ends.max())
            val x = beside?.let { it + 0.25f * (now - it) } ?: now
            beside = x
            direction = sideOf(x, direction)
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
         * the angle provisional: when TOF_YAW_DEG changes in sense.h, change it here, too. The thermal camera sits right
         * below the sensor.
         */
        const val TOF_X_MM = -36f
        private const val TOF_YAW_DEG = -1f
        /** An object counts as left or right when its middle is farther than this from the middle of the hand. A wide one: [offCenter]. */
        private const val SIDE_MM = 35f
        private const val SLACK_MM = 8f
        /** One zone is 5.625 degrees wide. */
        private const val ZONE_RAD = 0.0981748f
        /** The slope of the ray through every half zone, from the middle of zone 0 to the outer edge of zone 7. */
        private val SLOPE = FloatArray(16) { tan((it * 0.5f - 3.5f) * ZONE_RAD) }
        /** The slope of the ray through the middle of every column, with the turn of the sensor. */
        private val ACROSS = FloatArray(WIDTH) { tan((it - 3.5f) * ZONE_RAD + TOF_YAW_DEG * 0.0174533f) }

        /**
         * Where something counts for [sideOf], in mm from the middle of the hand (negative = left): its [mean] place and
         * both ends. The sensors sit beside the middle of the hand, so of a wall in front they see more on the left, and its
         * middle is there, too. Therefore something wider than the strip that counts as ahead loses what it has more
         * than that: it is only left or right when all of it lies on that side of the middle of the hand.
         */
        fun offCenter(mean: Float, from: Float, to: Float): Float {
            val extra = (to - from) / 2 - SIDE_MM
            if (extra <= 0) return mean
            // Of a wall that is only a little oblique, most zones that are equally near lie at one end, and so does the mean.
            val middle = (from + to) / 2
            val x = if (abs(middle) < abs(mean)) middle else mean
            return if (x < 0) minOf(0f, x + extra) else maxOf(0f, x - extra)
        }

        /** The side of something [x] mm right of the middle of the hand, see [offCenter]; [was]: the side it was on before. */
        fun sideOf(x: Float, was: Direction): Direction = when {
            // A little slack keeps it from jumping back and forth at the borders.
            x < (if (was == Direction.LEFT) SLACK_MM - SIDE_MM else -SIDE_MM) -> Direction.LEFT
            x > (if (was == Direction.RIGHT) SIDE_MM - SLACK_MM else SIDE_MM) -> Direction.RIGHT
            else -> Direction.AHEAD
        }
    }
}
