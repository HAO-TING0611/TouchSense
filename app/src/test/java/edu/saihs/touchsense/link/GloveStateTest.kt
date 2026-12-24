package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GloveStateTest {
    private val filter = DistanceFilter()

    /** A wall at 1.5 m with an object in the given columns; three images fill the filter. */
    private fun see(mm: Int, columns: IntRange): Distance {
        val zones = IntArray(DistanceFilter.ZONES) { if (it % 8 in columns && it / 8 in 2..5) mm else 1500 }
        repeat(2) { filter.next(zones) }
        return filter.next(zones)
    }

    @Test
    fun findsTheNearestObjectAndItsSide() {
        assertEquals(230 to Direction.LEFT, see(230, 0..1).let { it.nearestMm to it.direction })
        assertEquals(230 to Direction.AHEAD, see(230, 3..4).let { it.nearestMm to it.direction })
        assertEquals(410 to Direction.RIGHT, see(410, 6..7).let { it.nearestMm to it.direction })
    }

    @Test
    fun oneOddImageDoesNotCount() {
        see(400, 3..4)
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
}
