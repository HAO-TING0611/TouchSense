package edu.saihs.touchsense.fusion

import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalFilterTest {
    @Test
    fun farFromEveryUsablePixelTheMedianStandsIn() {
        // Only the first four columns work: 20 °C in the upper half, 30 °C in the lower one.
        val w = FusionCalib.THERMAL_W
        val h = FusionCalib.THERMAL_H
        val frame = FloatArray(w * h) { if (it % w >= 4) Float.NaN else if (it / w < h / 2) 20f else 30f }
        val out = ThermalFilter().update(frame)
        assertEquals("beside a usable pixel", 20f, out[4], 0f)
        assertEquals("at the other side", 25f, out[w - 1], 0.001f)
    }
}
