package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

class GloveStateTest {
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

    private fun link(stage: Int, errors: Int = 0, late: Boolean = false) =
        LinkState(open = true, glove = GloveStatus(3, 7, 9, stage, false, 0, 3, errors, "0.2.0"), thermalLate = late)

    @Test
    fun aThermalCameraSwitchedOffByLowBatteryIsNotAFault() {
        assertTrue(link(stage = 1, late = true).thermalBroken)
        assertTrue(link(stage = 0, errors = GloveStatus.ERR_THERMAL).thermalBroken)
        val low = link(stage = 2, late = true)
        assertTrue(low.thermalOff)
        assertFalse(low.thermalBroken)
    }

    private companion object {
        /** A table 10 cm under a level hand, as rows 4-7 see it. */
        val TABLE = intArrayOf(2036, 675, 400, 282)
    }
}
