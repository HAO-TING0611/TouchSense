package edu.saihs.touchsense.ui.detail

import edu.saihs.touchsense.link.Heat
import org.junit.Assert.assertEquals
import org.junit.Test

class HeatVisionTest {
    /** A cup at 62 °C, something at 8 °C, and one bad pixel at each end. */
    private val frame = ShortArray(Heat.PIXELS) {
        when (it) { 5 -> 15000; 6 -> -3000; in 100..102 -> 6200; in 200..202 -> 800; else -> 2500 }.toShort()
    }

    @Test
    fun oneBadPixelDoesNotCount() {
        val range = measuredRange(frame)
        assertEquals(800..6200, range)
        assertEquals(100, markedPixel(frame, range, coldest = false))
        assertEquals(200, markedPixel(frame, range, coldest = true))
    }

    @Test
    fun theSensorViewShowsEveryPixel() {
        val range = frame.min()..frame.max()
        assertEquals(5, markedPixel(frame, range, coldest = false))
        assertEquals(6, markedPixel(frame, range, coldest = true))
    }
}
