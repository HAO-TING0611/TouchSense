package edu.saihs.touchsense.link

import edu.saihs.touchsense.data.AlertEntity
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertTrackerTest {
    private val tracker = AlertTracker()

    /** A 25 °C picture with a few hot pixels in the left and right half. */
    private fun heat(left: Int = 2500, right: Int = 2500) = Heat(
        ShortArray(Heat.PIXELS) { i -> (if (i / 32 != 5) 2500 else when (i % 32) { in 2..4 -> left; in 20..22 -> right; else -> 2500 }).toShort() },
    )

    private fun alert(strong: Boolean, on: Boolean, temp: Int = 0) = tracker.onAlert(GloveProtocol.TempAlert(if (strong) GloveProtocol.TempLevel.VERY_HOT else GloveProtocol.TempLevel.HOT, on, temp))
    private fun coldAlert(on: Boolean, temp: Int) = tracker.onAlert(GloveProtocol.TempAlert(GloveProtocol.TempLevel.COLD, on, temp))
    private fun frames(heat: Heat) = tracker.onFrame(heat, 9000)
    private fun frame(heat: Heat) = frames(heat).also { assertTrue(it.size <= 1) }.firstOrNull()

    @Test
    fun theSameSharpObjectCountsOnceWhileItStays() {
        val scissors = GloveProtocol.SharpAlert(Hazard.SCISSORS, 100)
        assertTrue(tracker.onSharp(scissors, 1_000))
        assertFalse(tracker.onSharp(scissors, 9_000))
        assertFalse(tracker.onSharp(scissors, 18_000))                    // still there: 9 s after the last time
        assertTrue(tracker.onSharp(GloveProtocol.SharpAlert(Hazard.BLADE, 100), 19_000))
        assertTrue(tracker.onSharp(GloveProtocol.SharpAlert(Hazard.BLADE, 100), 30_000))
    }

    @Test
    fun oneBadPixelDoesNotCount() {
        val frame = ShortArray(Heat.PIXELS) { 2500 }
        frame[100] = 20000
        frame[200] = -3000
        assertEquals(2500, Heat(frame).peak)
        assertEquals(2500, Heat(frame).cold)
    }

    @Test
    fun criticalStaysAboveTheGlovesOwnLevels() {
        assertEquals(9000, criticalLevel(90f, 6000))
        assertEquals("another phone has raised the warning", 9600, criticalLevel(90f, 9500))
    }

    @Test
    fun hotObjectWithoutAnAlertIsNotRecorded() = assertNull(frame(heat(left = 9500)))

    @Test
    fun recordsEachRiseOnce() {
        alert(strong = false, on = true, temp = 5100)
        val caution = frame(heat(left = 5200))!!
        assertEquals(Severity.CAUTION, caution.severity)
        assertEquals(Side.LEFT, caution.side)
        assertEquals(5200, caution.temp)
        assertNull(frame(heat(left = 5300)))
        alert(strong = true, on = true, temp = 6100)      // the glove starts the new one before it ends the old one
        alert(strong = false, on = false)
        assertEquals(Severity.WARNING, frame(heat(left = 6200, right = 5500))!!.also { assertEquals("where the hottest spot is", Side.LEFT, it.side) }.severity)
        assertEquals(Severity.CRITICAL, frame(heat(right = 9100))!!.also { assertEquals(Side.RIGHT, it.side) }.severity)
        alert(strong = false, on = true, temp = 5800)     // cooling down
        alert(strong = true, on = false)
        assertNull(frame(heat(left = 5800)))
        alert(strong = false, on = false)
        assertNull(frame(heat()))
        alert(strong = false, on = true, temp = 5000)     // a new warning counts again
        assertEquals(Severity.CAUTION, frame(heat(left = 5000))!!.severity)
    }

    @Test
    fun suddenHeatMakesOneEntry() {
        alert(strong = true, on = true, temp = 9500)
        assertEquals(Severity.CRITICAL, frame(heat(left = 9500))!!.severity)
        assertNull(frame(heat(left = 9500)))
    }

    @Test
    fun shortAlertIsStillRecorded() {
        alert(strong = false, on = true, temp = 5400)
        alert(strong = false, on = false)
        assertEquals(5400, frame(heat(left = 4600))!!.temp)
        assertNull(frame(heat()))
    }

    @Test
    fun coldMakesOneEntryPerWarning() {
        coldAlert(on = true, temp = 480)
        val cold = frame(heat(right = 300))!!
        assertEquals(Severity.COLD, cold.severity)
        assertEquals(Side.RIGHT, cold.side)
        assertEquals(300, cold.temp)
        assertNull(frame(heat(right = 200)))
        coldAlert(on = false, temp = 900)
        coldAlert(on = true, temp = 500)
        assertEquals(Side.LEFT, frame(heat(left = 450))!!.side)
    }

    /** The camera sits 36 mm beside the middle of the hand: 10 cm in front of the hand is in the right half of its picture. */
    @Test
    fun aSmallThingStraightAheadIsNotOnTheRight() {
        for (celsius in listOf(5500, 400)) {
            fun side(column: Int, mm: Int): Side {
                if (celsius > 2500) alert(strong = false, on = true, temp = celsius) else coldAlert(on = true, temp = celsius)
                val frame = ShortArray(Heat.PIXELS) { i -> (if (i / 32 in 10..12 && i % 32 in column - 1..column + 1) celsius else 2500).toShort() }
                return frame(Heat(frame, distanceMm = mm))!!.side.also { tracker.clear() }
            }
            assertEquals(Side.AHEAD, side(22, 100))
            assertEquals(Side.AHEAD, side(18, 300))
            assertEquals(Side.LEFT, side(10, 300))
            assertEquals(Side.RIGHT, side(24, 300))
        }
    }

    @Test
    fun theHistoryKeepsTheSide() {
        for (side in Side.entries) assertEquals(side, AlertEntity(severity = 0, side = side.bits, maxTempCenti = 0, timestampMillis = 0).toAlert().side)
    }

    @Test
    fun hotAndColdTogetherMakeTwoEntries() {
        alert(strong = false, on = true, temp = 5500)
        coldAlert(on = true, temp = 400)
        assertEquals(listOf(Severity.CAUTION, Severity.COLD), frames(heat(left = 5500, right = 400)).map { it.severity })
    }
}
