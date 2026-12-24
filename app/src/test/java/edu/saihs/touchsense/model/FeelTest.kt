package edu.saihs.touchsense.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the app says the motors do; the glove's own side is firmware/sensor/src/core/vocab.cpp. */
class FeelTest {
    private fun feel(pattern: Int, danger: Severity? = null, side: Direction = Direction.AHEAD, cm: Int? = 40) =
        feltOf(pattern, danger, side, cm, nearCm = 15, warmSide = Direction.LEFT)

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
        for (s in Severity.entries) assertTrue(buzzOf(s).all { it.motors == Motor.ALL })
    }

    private val left = Motor.LEFT.mask
    private val front = Motor.FRONT.mask
    private val right = Motor.RIGHT.mask
    private val back = Motor.BACK.mask

    /** ERM4, ERM5, ERM6 and ERM2, and all of them, as in protocol/PROTOCOL.md. */
    @Test
    fun theMasksAreTheOnesOfTheGlove() {
        assertEquals(listOf(0x08, 0x10, 0x20, 0x02), listOf(left, front, right, back))
        assertEquals(0x3A, Motor.ALL)
        assertEquals(Motor.ALL, Motor.entries.sumOf { it.mask })
    }

    /** The same cases as in firmware/sensor/test/test_core.cpp. */
    @Test
    fun aMotorThatIsOffNeverRunsAndOthersTakeOverItsPrompts() {
        for (off in Motor.entries) assertEquals("$off", Motor.ALL and off.mask.inv(), Motor.running(Motor.ALL, Motor.ALL and off.mask.inv()))
        assertEquals("left and right for the back one", left or right, Motor.running(back, Motor.ALL and back.inv()))
        assertEquals("only the ones that are on", right, Motor.running(back, front or right))
        for (m in listOf(left, front, right)) assertEquals("nobody takes over for the others", 0, Motor.running(m, Motor.ALL and m.inv()))
    }

    @Test
    fun whichMotorsPlayEachPattern() {
        fun motors(pattern: Int) = feel(pattern, side = Direction.RIGHT).buzz.map { it.motors }       // warm on the left
        assertEquals("the nearest object", listOf(right), motors(0x01))
        assertEquals("the same, not recognized", listOf(right, back), motors(0x12))
        assertEquals("warmth", listOf(left), motors(0x02))
        assertEquals("switched", listOf(back), motors(0x10))
        assertEquals("no recognition", listOf(left, back, right), motors(0x11))
        assertEquals("low battery", List(2) { left or right }, motors(0x13))
        assertEquals("shutting down", List(3) { left or back or right }, motors(0x14))
        assertEquals("over", listOf(back), motors(0x21))
        for (pattern in listOf(0x20, 0x30)) assertEquals(setOf(Motor.ALL), motors(pattern).toSet())
        val warm = Direction.entries.map { feltOf(0x02, null, Direction.AHEAD, null, 15, warmSide = it).buzz.single().motors }
        assertEquals("warm on the left, in the middle, on the right", listOf(left, back, right), warm)
    }

    @Test
    fun theNearerTheFaster() {
        val pauses = listOf(60, 25, 10).map { guideBuzz(Direction.LEFT, it, nearCm = 15).offMs }
        assertEquals(pauses.sortedDescending(), pauses)
        assertEquals(3, pauses.toSet().size)
        assertEquals(listOf(left, front, right), Direction.entries.map { guideBuzz(it, 60, 15).motors })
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
    }

    @Test
    fun lowBatteryIsOneLongAndOneShort() {
        assertEquals(listOf(500 to 250, 150 to 300), feel(0x13).buzz.map { it.onMs to it.offMs })
    }

    @Test
    fun somethingUnknownPulsesAtTheFastPace() {
        assertEquals(feel(0x12, cm = 5).buzz, feel(0x12, cm = null).buzz)
        assertEquals("the glove plays it only close to an object", feel(0x12, cm = 5).buzz, feel(0x12, cm = 60).buzz)
    }
}
