package edu.saihs.touchsense.vision

import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.Detection
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Thing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DetectionsTest {
    private val knife = Box(0.1f, 0.2f, 0.5f, 0.3f)

    /** A pixel of the turned square and the box around it must lead back to the same place. */
    @Test
    fun turnsBackToTheSamePlace() {
        val size = 8
        for (turn in Turn.entries) for (row in 0 until size) for (column in 0 until size) {
            val b = turn.back(Box(column / 8f, row / 8f, (column + 1) / 8f, (row + 1) / 8f))
            assertEquals("$turn $column $row", (b.top * size).toInt() * size + (b.left * size).toInt(), turn.source(column, row, size))
        }
    }

    /** Turned to the right, the bottom left corner of the picture is at the top left. */
    @Test
    fun turnsTheRightWay() = assertEquals(7 * 8, Turn.RIGHT.source(0, 0, 8))

    @Test
    fun readsTheModelOutput() {
        // Three places, two kinds: the first two show the same thing, the third is below the limit.
        val out = floatArrayOf(208f, 210f, 50f, 104f, 104f, 50f, 100f, 100f, 20f, 40f, 40f, 20f, 0.1f, 0.6f, 0.2f, 0.8f, 0.3f, 0.1f)
        val found = readOutput(out, 3, 416).single()
        assertEquals(1, found.kind)
        assertEquals(0.8f, found.confidence)
        assertEquals(158f / 416, found.box.left, 1e-5f)
        assertEquals(124f / 416, found.box.bottom, 1e-5f)
    }

    @Test
    fun aSureHarmlessThingWins() {
        val kinds = listOf(Hazard.BLADE, null)
        val spoon = Found(1, 0.9f, knife)
        assertTrue(sharpOnly(listOf(Found(0, 0.6f, knife), spoon), kinds).isEmpty())
        val other = Found(0, 0.4f, Box(0.6f, 0.6f, 0.9f, 0.9f))
        assertEquals(listOf(Detection(Hazard.BLADE, 0.95f, knife), Detection(Hazard.BLADE, 0.4f, other.box)), sharpOnly(listOf(other, Found(0, 0.95f, knife), spoon), kinds))
    }

    @Test
    fun readsTheClassFile() {
        val glass = Kind("3 broken glass")
        assertEquals(Hazard.SHARD, glass.hazard)
        assertNull(glass.thing)
        val cup = Kind("0 cup")
        assertNull(cup.hazard)
        assertEquals(Thing.CUP, cup.thing)
        assertTrue(Kind("0 hand").body)
        assertEquals(Thing.KNIFE, Kind("1 kitchen knife").thing)
    }

    /** A name on the screen that the bundled model does not know could never appear. */
    @Test
    fun theModelKnowsEveryName() {
        val lines = File("src/main/assets/sharp_classes.txt").readLines().filter { it.isNotBlank() }
        assertEquals(Thing.entries.toSet(), lines.mapNotNull { Kind(it).thing }.toSet())
        assertEquals(lines.size, lines.toSet().size)
    }

    @Test
    fun darkOrCoveredIsNotClear() {
        val view = ViewCheck()
        fun picture(light: Int, contrast: Int) = FloatArray(100) { (light + if (it % 2 == 0) contrast else -contrast).toFloat() }
        assertTrue(view.clear(picture(120, 40)))
        assertFalse(view.clear(picture(10, 8)))
        assertFalse(view.clear(picture(24, 12)))       // not clear again yet
        assertTrue(view.clear(picture(40, 12)))
        assertTrue(view.clear(picture(24, 8)))         // still clear
        assertFalse(view.clear(picture(120, 2)))
    }
}
