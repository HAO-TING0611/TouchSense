package edu.saihs.touchsense.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** The rules for changing one of the glove's temperature levels. */
class HeatLevelsTest {
    private val levels = HeatLevels(cautionC = 50f, warningC = 60f, criticalC = 90f, coldC = 5f)

    @Test
    fun aLevelPushesTheOthersAlong() {
        assertEquals(levels.copy(cautionC = 59f), levels.withCaution(59f))
        assertEquals(HeatLevels(60f, 61f, 90f, 5f), levels.withCaution(60f))
        assertEquals(HeatLevels(95f, 96f, 97f, 5f), levels.withCaution(95f))
        assertEquals(HeatLevels(39f, 40f, 90f, 5f), levels.withWarning(40f))
        assertEquals(HeatLevels(50f, 90f, 91f, 5f), levels.withWarning(90f))
        assertEquals(HeatLevels(48f, 49f, 50f, 5f), levels.withCritical(50f))
        assertEquals(levels.copy(coldC = 7f), levels.withCold(7f))
    }

    /** The glove takes 25-150 °C for caution and warning, caution always below warning, and -20 to 20 °C for cold. */
    @Test
    fun staysWithinWhatTheGloveTakes() {
        assertEquals(levels.copy(cautionC = 25f), levels.withCaution(0f))
        assertEquals(HeatLevels(149f, 150f, 151f, 5f), levels.withCaution(200f))
        assertEquals(HeatLevels(25f, 26f, 90f, 5f), levels.withWarning(0f))
        assertEquals(HeatLevels(50f, 150f, 151f, 5f), levels.withWarning(200f))
        assertEquals(HeatLevels(25f, 26f, 27f, 5f), levels.withCritical(0f))
        assertEquals(levels.copy(criticalC = 151f), levels.withCritical(200f))
        assertEquals(-20f, levels.withCold(-21f).coldC, 0f)
        assertEquals(20f, levels.withCold(21f).coldC, 0f)
    }
}
