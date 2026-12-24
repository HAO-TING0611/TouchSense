package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import kotlin.math.tan

/**
 * One 32x24 thermal image (°C x100, row-major) with its hottest and coldest spot. [usable] is false where the camera has
 * no reading: [frame] repeats a neighbor there, only for the eye. [was]: [hotSide] of the image before. [distanceMm]: how
 * far away the nearest object was at that moment, null when nobody knows.
 *
 * The rules are those of readTemp in firmware/sensor/src/core/sense.cpp: change both together. Otherwise the app shows
 * another temperature or side than the one the glove goes by.
 */
class Heat(val frame: ShortArray, private val usable: BooleanArray? = null, was: Direction = Direction.AHEAD, distanceMm: Int? = null) {
    val peak: Int
    val cold: Int
    /** The hottest spot in each half of the image. */
    val peakLeft: Int
    val peakRight: Int
    /** On which side of the middle of the hand the hottest spot is; a wide one: [DistanceFilter.offCenter]. */
    val hotSide: Direction
    /** The same for the coldest spot. Only for the alert history: the glove warns of cold without a side. */
    val coldSide: Direction

    init {
        val byHeat = frame.indices.filter(::measured).sortedBy { frame[it] }
        // One bad pixel must not count: skip the single hottest and coldest one.
        val hot = byHeat.dropLast(1).ifEmpty { byHeat }
        peak = frame[hot.last()].toInt()
        cold = frame[byHeat.drop(1).ifEmpty { byHeat }.first()].toInt()
        // A half without any reading takes the value of the other one.
        peakLeft = hot.lastOrNull(::isLeft)?.let { frame[it].toInt() } ?: peak
        peakRight = hot.lastOrNull { !isLeft(it) }?.let { frame[it].toInt() } ?: peak

        // The camera sits beside the middle of the hand. So the same column means another side when the spot is farther away.
        val mm = maxOf(distanceMm ?: USUAL_MM, NEAREST_MM)
        fun side(spot: IntRange, was: Direction): Direction {
            val columns = byHeat.filter { frame[it] in spot }.map { it % WIDTH }.sorted()
            // Without the outer tenth and two more at both ends: one or two pixels as hot somewhere else must not make a mug
            // as wide as a pan. Half a meter away a mug has only a few pixels.
            val outer = minOf(columns.size / 10 + 2, columns.lastIndex / 2)
            fun at(column: Number) = DistanceFilter.TOF_X_MM + mm * tan((column.toFloat() - (WIDTH - 1) / 2f) * COLUMN_RAD)
            return DistanceFilter.sideOf(DistanceFilter.offCenter(at(columns.average()), at(columns[outer]), at(columns[columns.lastIndex - outer])), was)
        }
        // A spot is all that differs by at most 2 °C.
        hotSide = side(peak - 200..peak, was)
        coldSide = side(cold..cold + 200, Direction.AHEAD)
    }

    /** The image in °C, NaN where the camera has no reading. */
    fun celsius() = FloatArray(PIXELS) { if (measured(it)) frame[it] / 100f else Float.NaN }

    /** Pixels at or above [level] (°C x100) in the left and right half. */
    fun hotPixels(level: Int): Pair<Int, Int> {
        val (left, right) = frame.indices.filter { frame[it] >= level && measured(it) }.partition(::isLeft)
        return left.size to right.size
    }

    private fun measured(pixel: Int) = usable?.get(pixel) != false
    private fun isLeft(pixel: Int) = pixel % WIDTH < WIDTH / 2

    companion object {
        const val WIDTH = 32
        const val HEIGHT = 24
        const val PIXELS = WIDTH * HEIGHT
        /** One column is 3.125 degrees wide. */
        private const val COLUMN_RAD = 0.0545415f
        /** How far away a spot is taken to be when nobody knows. */
        private const val USUAL_MM = 300
        /** Any nearer, and nothing that the camera sees would count as right. */
        private const val NEAREST_MM = 100
    }
}
