package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.tan

class LinkStateTest {
    private val filter = DistanceFilter()

    /** What the sensor sees of a [wide] mm wide object whose middle is [x] mm right of the middle of the hand, before a wall. */
    private fun scene(x: Int, mm: Int, wide: Int = 70, wall: Int = 1500, table: Boolean = false) = IntArray(DistanceFilter.ZONES) {
        // The sensor sits 36 mm left of the middle and is turned 1 degree to the left; one zone is 5.625 degrees.
        val at = -36 + mm * tan(Math.toRadians((it % 8 - 3.5) * 5.625 - 1))
        if (it / 8 in 1..5 && abs(at - x) <= wide / 2) mm else if (table && it / 8 >= 4) TABLE[it / 8 - 4] else wall
    }

    /** The same image until the smoothing has settled. */
    private fun see(zones: IntArray, filter: DistanceFilter = DistanceFilter()): Pair<Int?, Direction> {
        repeat(20) { filter.next(zones) }
        return filter.next(zones).let { it.nearestMm to it.direction }
    }

    @Test
    fun theSideIsJudgedFromTheMiddleOfTheHand() {
        for (mm in listOf(150, 230, 400, 600)) assertEquals("$mm mm", mm to Direction.AHEAD, see(scene(0, mm)))
        for (mm in listOf(150, 230, 400, 600)) assertEquals("$mm mm", mm to Direction.LEFT, see(scene(-80, mm)))
        for (mm in listOf(400, 600)) assertEquals("$mm mm", mm to Direction.RIGHT, see(scene(80, mm)))
    }

    /** The sensor sees more of a wide thing on the left, because it sits there. */
    @Test
    fun aWideThingInFrontIsAhead() {
        for (mm in listOf(120, 150, 300, 600)) {
            assertEquals("a wall at $mm mm", mm to Direction.AHEAD, see(scene(0, mm, wide = 4000)))
            assertEquals("a box at $mm mm", mm to Direction.AHEAD, see(scene(0, mm, wide = 300)))
        }
        for (mm in listOf(300, 600)) {
            assertEquals("$mm mm", mm to Direction.LEFT, see(scene(-200, mm, wide = 300)))
            assertEquals("$mm mm", mm to Direction.RIGHT, see(scene(200, mm, wide = 300)))
        }
    }

    /**
     * slightly_oblique_wall_is_in_the_middle in firmware/sensor/test/test_core.cpp: only a wall and a table. The nearest
     * zones are on the left.
     */
    @Test
    fun aSlightlyObliqueWallIsAhead() {
        assertEquals(344 to Direction.AHEAD, see(intArrayOf(
            344, 347, 349, 354, 357, 359, 365, 369,
            351, 352, 356, 362, 364, 367, 375, 375,
            355, 359, 366, 369, 369, 376, 378, 382,
            359, 362, 371, 369, 375, 381, 386, 390,
            275, 295, 311, 302, 314, 331, 351, 356,
            182, 190, 209, 206, 214, 220, 227, 248,
            0, 0, 0, 150, 153, 161, 167, 173,
            0, 0, 0, 117, 130, 109, 107, 0,
        )))
    }

    /** The cases of side_is_judged_from_the_middle_of_the_hand in firmware/sensor/test/test_core.cpp. */
    @Test
    fun agreesWithTheFirmwareOnSingleColumns() {
        val expected = listOf(
            Triple(3, 200, Direction.LEFT), Triple(5, 200, Direction.AHEAD), Triple(7, 200, Direction.AHEAD),
            Triple(4, 600, Direction.AHEAD), Triple(7, 600, Direction.RIGHT), Triple(0, 600, Direction.LEFT),
        )
        for ((column, mm, side) in expected) {
            assertEquals("column $column at $mm mm", mm to side, see(IntArray(DistanceFilter.ZONES) { if (it / 8 in 1..3 && it % 8 == column) mm else 0 }))
        }
    }

    @Test
    fun aTableIsNotAnObject() {
        assertEquals(null to Direction.AHEAD, see(IntArray(DistanceFilter.ZONES) { if (it / 8 >= 4) TABLE[it / 8 - 4] else 0 }))
        // The table is nearer than the wall and, at the bottom of the image, nearer than the object.
        assertEquals(1500, see(scene(0, 1500, table = true)).first)
        assertEquals(380 to Direction.AHEAD, see(scene(0, 380, table = true)))
        assertEquals(380 to Direction.LEFT, see(scene(-80, 380, table = true)))
        assertEquals(380 to Direction.RIGHT, see(scene(80, 380, table = true)))
    }

    /** Recorded with the glove, the same image as in firmware/sensor/test/test_core.cpp: a bottle on the left, 23.5 cm away, on a table. */
    @Test
    fun findsARealBottleOnATable() {
        val zones = intArrayOf(
            440, 387, 237, 254, 428, 441, 443, 447,
            443, 351, 239, 266, 430, 444, 446, 448,
            445, 318, 238, 267, 435, 449, 450, 452,
            449, 322, 234, 271, 436, 451, 454, 457,
            438, 270, 234, 260, 278, 435, 444, 450,
            264, 241, 224, 233, 257, 286, 305, 324,
            190, 182, 183, 188, 188, 189, 199, 209,
            79, 80, 125, 120, 106, 94, 98, 0,
        )
        val (mm, side) = see(zones)
        assertTrue("$mm", mm in 224..245)
        assertEquals(Direction.LEFT, side)
        // The pictures of the distances still need the table.
        assertSame(zones, DistanceFilter().next(zones).zones)
    }

    /**
     * wall_right_behind_the_bottle_does_not_pull_the_side in firmware/sensor/test/test_core.cpp: a bottle ahead, 34 cm
     * away, with the wall about 2 cm behind it.
     */
    @Test
    fun aWallRightBehindTheBottleDoesNotPullTheSide() {
        val (mm, side) = see(intArrayOf(
            354, 355, 359, 363, 365, 337, 363, 379,
            360, 362, 366, 372, 369, 345, 375, 383,
            365, 369, 374, 378, 358, 339, 383, 392,
            367, 370, 375, 379, 368, 351, 390, 398,
            297, 309, 314, 318, 314, 322, 358, 375,
            193, 203, 214, 219, 221, 238, 254, 270,
            147, 149, 152, 158, 163, 169, 177, 184,
            63, 92, 107, 125, 139, 120, 0, 0,
        ))
        assertTrue("$mm", mm in 327..347)
        assertEquals(Direction.AHEAD, side)
    }

    /**
     * bottle_on_the_right_wins_over_the_edge_of_the_table in firmware/sensor/test/test_core.cpp: a bottle on the right, 29 cm
     * away, that only the last column sees. The lower half reads a mix of the table and the wall.
     */
    @Test
    fun aBottleOnTheRightWinsOverTheEdgeOfTheTable() {
        val (mm, side) = see(intArrayOf(
            357, 359, 363, 367, 372, 375, 378, 286,
            359, 360, 365, 371, 374, 379, 381, 295,
            360, 364, 369, 373, 377, 381, 383, 300,
            362, 366, 372, 375, 378, 384, 385, 306,
            363, 365, 292, 299, 375, 381, 385, 300,
            332, 259, 262, 235, 268, 276, 351, 285,
            263, 250, 249, 255, 261, 266, 270, 259,
            168, 157, 159, 182, 190, 185, 194, 0,
        ))
        assertTrue("$mm", mm in 276..306)
        assertEquals(Direction.RIGHT, side)
        // Something very near still counts when only the lower half sees it.
        assertEquals(90, see(IntArray(DistanceFilter.ZONES) { if (it >= 48 && it % 8 in 3..5) 90 else 400 }).first)
    }

    @Test
    fun theSideDoesNotJumpAtTheBorders() {
        fun column(column: Int, mm: Int) = IntArray(DistanceFilter.ZONES) { if (it / 8 in 1..3 && it % 8 == column) mm else 0 }
        val between = column(4, 190)                     // 30 mm left: between the borders for coming (35) and going (27)
        assertEquals(Direction.AHEAD, see(between).second)
        see(column(3, 200), filter)
        assertEquals(Direction.LEFT, see(between, filter).second)
        assertEquals(Direction.AHEAD, see(column(4, 380), filter).second)      // 24 mm left
        // One odd image does not move it; after a moment without an object the next one counts at once.
        see(column(5, 285), filter)
        assertEquals(Direction.AHEAD, filter.next(column(3, 200)).direction)
        filter.next(IntArray(DistanceFilter.ZONES))
        assertEquals(Direction.LEFT, filter.next(column(3, 200)).direction)
    }

    @Test
    fun oneOddImageDoesNotCount() {
        repeat(2) { filter.next(IntArray(DistanceFilter.ZONES) { 400 }) }
        assertEquals(400, filter.next(IntArray(DistanceFilter.ZONES) { if (it == 27) 60 else 400 }).nearestMm)
    }

    @Test
    fun zeroMeansNothingMeasured() {
        repeat(2) { filter.next(IntArray(DistanceFilter.ZONES)) }
        assertNull(filter.next(IntArray(DistanceFilter.ZONES)).nearestMm)
    }

    private fun link(lifecycle: Int = 3, errors: Int = 0, late: Boolean = false) =
        LinkState(open = true, glove = GloveStatus(lifecycle, 7, 9, 0, false, 0, 3, errors, "0.2.0"), thermalLate = late)

    @Test
    fun namesTheProblemAndNotItsConsequences() {
        assertNull(link().problem)
        assertEquals(LinkProblem.NO_THERMAL, link(late = true).problem)
        assertEquals(LinkProblem.NO_THERMAL, link(errors = GloveStatus.ERR_THERMAL).problem)
        assertEquals("its sensors are stopped", LinkProblem.TESTING, link(lifecycle = GloveStatus.LC_TEST, late = true).problem)
        assertEquals(LinkProblem.INCOMPATIBLE, LinkState(open = true, incompatible = true).problem)
    }

    // ------------------------------------------------ The thermal image

    /** 25 °C everywhere, except [spots] (row to column) with [t]; [readable]: the columns with a reading, as in a camera mounted sideways. */
    private fun heat(vararg spots: Pair<Int, Int>, t: Int = 7000, readable: IntRange = 0..31, was: Direction = Direction.AHEAD, mm: Int? = null): Heat {
        val p = ByteBuffer.allocate(Heat.PIXELS * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until Heat.PIXELS) p.putShort((if (i % 32 !in readable) Short.MIN_VALUE.toInt() else if (i / 32 to i % 32 in spots) t else 2500).toShort())
        return GloveProtocol.parseThermal(p.array(), was, mm)!!
    }

    /** The sides in temperature_ignores_one_bad_pixel and thermal_module_turned_90_degrees_is_shown_upright in firmware/sensor/test/test_core.cpp. */
    @Test
    fun theHotSideIsTheOneOfTheFirmware() {
        assertEquals(Direction.RIGHT, heat(5 to 30, 6 to 30).hotSide)
        assertEquals(Direction.RIGHT, heat(16 to 24, 17 to 24, readable = 4..27).hotSide)
        assertEquals(Direction.LEFT, heat(16 to 6, 17 to 6, readable = 4..27).hotSide)
    }

    /** A pan of 28 cm in front of the hand: its middle is on the left of the picture when it does not fit in. */
    @Test
    fun aWideHotThingInFrontIsAhead() {
        fun side(columns: IntRange, mm: Int) =
            heat(*(4..19).flatMap { row -> columns.map { row to it } }.toTypedArray(), readable = 4..27, mm = mm).hotSide
        assertEquals("10 cm away", Direction.AHEAD, side(4..27, 100))
        assertEquals("20 cm away", Direction.AHEAD, side(7..27, 200))
        assertEquals(Direction.LEFT, side(4..12, 200))
        assertEquals(Direction.RIGHT, side(22..27, 300))
        assertEquals("the same everywhere", Direction.AHEAD, heat().hotSide)
    }

    /** stray_warm_pixels_do_not_make_a_mug_wide in firmware/sensor/test/test_core.cpp. */
    @Test
    fun strayWarmPixelsDoNotMakeAMugWide() {
        fun side(rows: Int, columns: IntRange, strays: Int, column: Int, mm: Int): Direction {
            val mug = (8 until 8 + rows).flatMap { row -> columns.map { row to it } }
            return heat(*(mug + List(strays) { 12 + it to column }).toTypedArray(), mm = mm).hotSide
        }
        for (n in listOf(0, 1, 4)) {
            assertEquals("$n", Direction.LEFT, side(8, 6..12, n, 26, 300))
            assertEquals("$n", Direction.RIGHT, side(8, 22..27, n, 5, 300))
        }
        // Farther away the mug has only 8 pixels.
        for (n in 0..2) {
            assertEquals("$n", Direction.LEFT, side(4, 9..10, n, 26, 500))
            assertEquals("$n", Direction.RIGHT, side(4, 24..25, n, 5, 500))
        }
    }

    /** What lies in front of the middle of the hand is farther right in the picture the nearer it is. */
    @Test
    fun theHotSideIsJudgedFromTheMiddleOfTheHand() {
        fun side(column: Int, mm: Int?) = heat(5 to column, 6 to column, mm = mm).hotSide
        for ((mm, ahead) in listOf(100 to 22, 300 to 18, null to 18)) {
            assertEquals("$mm mm", Direction.AHEAD, side(ahead, mm))
            assertEquals("$mm mm", Direction.LEFT, side(10, mm))
            assertEquals("$mm mm", Direction.RIGHT, side(27, mm))
        }
        assertEquals("farther away the same column is on the right", Direction.RIGHT, side(22, 300))
        assertEquals("a false short distance does not put everything on the left", Direction.RIGHT, side(27, 20))
    }

    /** warm_side_does_not_flicker_at_a_border in firmware/sensor/test/test_core.cpp. */
    @Test
    fun theHotSideDoesNotFlickerAtABorder() {
        var side = Direction.AHEAD
        val sides = List(80) { i -> (15 + i % 2).let { x -> heat(0 to x, 1 to x, t = 4000, was = side).hotSide }.also { side = it } }
        assertEquals(setOf(Direction.LEFT), sides.toSet())
        assertEquals("coming from the middle", Direction.AHEAD, heat(0 to 16, 1 to 16, was = Direction.AHEAD).hotSide)
    }

    @Test
    fun aBadPixelAtTheEdgeOfTheReadingsDoesNotCount() {
        // The frame repeats columns 4 and 27 in the four beside them, so one bad pixel there fills five.
        for (column in listOf(4, 27)) {
            val hot = heat(5 to column, t = 20000, readable = 4..27)
            assertEquals("column $column", 2500, hot.peak)
            assertEquals("column $column", 1, hot.hotPixels(2600).run { first + second })
            assertEquals("column $column", 2500, heat(5 to column, t = -3000, readable = 4..27).cold)
        }
        assertEquals("only what was measured is counted", 0 to 2, heat(5 to 27, 6 to 27, readable = 4..27).hotPixels(5000))
    }

    @Test
    fun aHalfWithoutReadingsTakesTheOtherOnesValues() {
        val h = heat(5 to 20, 6 to 20, readable = 16..31)
        assertEquals(7000 to 7000, h.peakLeft to h.peakRight)
        assertEquals(2500, h.cold)
        val single = GloveProtocol.parseThermal(ByteArray(Heat.PIXELS * 2) { if (it % 2 == 1) 0x80.toByte() else 0 }.also { it[0] = 0; it[1] = 0x0A })!!
        assertEquals("one pixel is all there is", 2560 to 2560, single.peak to single.cold)
    }

    private companion object {
        /**
         * A table 10 cm under the sensor when the sensor looks straight ahead, as rows 4-7 see it. The hand then points
         * 5 degrees down. On a level hand the sensor looks 5 degrees up and row 5 looks past the table: the filter does
         * not remove that table yet.
         */
        val TABLE = intArrayOf(2036, 675, 400, 282)
    }
}
