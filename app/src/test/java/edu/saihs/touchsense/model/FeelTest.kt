package edu.saihs.touchsense.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the app says the motors do; the glove's own side is firmware/sensor/src/core/vocab.cpp. */
class FeelTest {
    private fun feel(pattern: Int, danger: Severity? = null, side: Direction = Direction.AHEAD, cm: Int? = 40, distanceOnly: Boolean = false) =
        feltOf(pattern, danger, side, cm, nearCm = 15, warmSide = Direction.LEFT, distanceOnly)

    @Test
    fun theWarningsCanBeToldApart() {
        // Long and short as the app writes it: three short, one long and so on.
        fun code(s: Severity) = buzzOf(s).joinToString("") { if (it.onMs > 300) "—" else "·" }
        assertEquals("···—", code(Severity.SHARP))
        assertEquals("——", code(Severity.WARNING))
        assertEquals("——", code(Severity.CAUTION))
        assertEquals("—··", code(Severity.COLD))
        assertTrue("warm pauses longer than hot", buzzOf(Severity.CAUTION).last().offMs > buzzOf(Severity.WARNING).last().offMs)
        assertEquals("the glove has only two heat levels", buzzOf(Severity.WARNING), buzzOf(Severity.CRITICAL))
        for (s in Severity.entries) assertTrue(buzzOf(s).all { it.motors == Motor.entries.sumOf { m -> m.mask } })
    }

    @Test
    fun aGloveWithFourMotorsKeepsLeftAndRight() {
        val four = Motor.WRIST_MIDDLE.mask or Motor.FINGERS.sumOf { it.mask }
        assertEquals("the value for four motors in protocol/PROTOCOL.md", 0x3A, four)
        assertEquals(four, Motor.FOUR)
        assertEquals(Motor.entries.sumOf { it.mask }, Motor.SIX)
        assertTrue(Motor.isFour(four) && !Motor.isFour(0x3F) && !Motor.isFour(0x3E) && !Motor.isFour(0))
        assertEquals(four, Motor.running(0x3F, four))
        assertEquals("battery: both sides", Motor.FINGER_LEFT.mask or Motor.FINGER_RIGHT.mask, Motor.running(Motor.WRIST_LEFT.mask or Motor.WRIST_RIGHT.mask, four))
        assertEquals("six motors stay as they are", Motor.WRIST_LEFT.mask, Motor.running(Motor.WRIST_LEFT.mask, 0x3F))
    }

    @Test
    fun aMotorThatIsSwitchedOffIsStillThere() {
        for (off in listOf(Motor.FINGER_LEFT, Motor.FINGER_MIDDLE, Motor.FINGER_RIGHT, Motor.WRIST_MIDDLE)) assertEquals("$off", Motor.FOUR, Motor.fitted(Motor.FOUR and off.mask.inv()))
        for (off in Motor.entries) assertEquals("$off", Motor.SIX, Motor.fitted(Motor.SIX and off.mask.inv()))
        assertEquals("nobody knows", Motor.SIX, Motor.fitted(0))
    }

    @Test
    fun theTwoAtTheWristBringSixBack() {
        for (m in Motor.FINGERS + Motor.WRIST_MIDDLE) assertEquals(Motor.SIX, Motor.fitted(m.mask or (Motor.SIX xor Motor.FOUR)))
        assertEquals(setOf(Motor.WRIST_LEFT, Motor.WRIST_RIGHT), Motor.entries.filter { (Motor.SIX xor Motor.FOUR) and it.mask != 0 }.toSet())
    }

    @Test
    fun theNearerTheFaster() {
        val pauses = listOf(60, 25, 10).map { guideBuzz(Direction.LEFT, it, nearCm = 15).offMs }
        assertEquals(pauses.sortedDescending(), pauses)
        assertEquals(3, pauses.toSet().size)
        assertEquals(Motor.FINGER_RIGHT.mask, guideBuzz(Direction.RIGHT, 60, 15).motors)
    }

    @Test
    fun whatEachPatternMeans() {
        val feels = mapOf(
            0x00 to Feel.STILL, 0x01 to Feel.GUIDE, 0x02 to Feel.WARMTH, 0x10 to Feel.SWITCHED, 0x11 to Feel.NO_RECOGNITION, 0x12 to Feel.GUIDE_UNKNOWN, 0x13 to Feel.BATTERY,
            0x14 to Feel.SHUTDOWN, 0x20 to Feel.DANGER, 0x21 to Feel.CLEARED, 0x30 to Feel.FAULT, 0x80 to Feel.TEST, 0x7F to Feel.STILL,
        )
        for ((pattern, expected) in feels) assertEquals("0x%02X".format(pattern), expected, feel(pattern).feel)
        assertTrue("nothing is drawn for a still glove", feel(0x00).buzz.isEmpty())
    }

    @Test
    fun aWarningPlaysWhatIsInView() {
        assertEquals(buzzOf(Severity.SHARP), feel(0x20, Severity.SHARP).buzz)
        assertTrue("the app may not know why yet", feel(0x20).let { it.danger == null && it.buzz.isNotEmpty() })
        assertEquals("with a low battery only the distance warns", Feel.TOO_CLOSE, feel(0x20, Severity.WARNING, distanceOnly = true).feel)
    }
}
