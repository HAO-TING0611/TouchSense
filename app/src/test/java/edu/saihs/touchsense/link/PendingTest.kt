package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Feature
import edu.saihs.touchsense.model.GloveFunction
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which switches wait for the glove's answer. */
class PendingTest {
    private val on = Feature.THERMAL or Feature.SHARP

    @Test
    fun onlyTheOnesThatWereSwitched() {
        assertEquals(emptySet<GloveFunction>(), DeviceRepository.pending(on, null))
        assertEquals(emptySet<GloveFunction>(), DeviceRepository.pending(on, on))
        assertEquals(setOf(GloveFunction.GRASP), DeviceRepository.pending(on, on or Feature.GRASP))
        assertEquals(setOf(GloveFunction.SHARP, GloveFunction.GRASP), DeviceRepository.pending(on, Feature.THERMAL or Feature.GRASP))
        assertEquals("nothing known yet", emptySet<GloveFunction>(), DeviceRepository.pending(null, on))
    }
}
