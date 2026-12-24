package edu.saihs.touchsense.scene

import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.HeatLevels
import edu.saihs.touchsense.model.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

/** Which places of a temperature picture are marked, and how their outlines look. */
class HeatMapTest {
    private val levels = HeatLevels(cautionC = 50f, warningC = 60f, criticalC = 90f, coldC = 10f)
    private val w = 320
    private val h = 240

    private fun map(temp: (Int, Int) -> Float) = HeatMap.of(FloatArray(w * h) { temp(it % w, it / w) }, w, h, levels)

    /** The length of an outline in pixels. */
    private fun length(m: HeatMark) = m.outline.toList().chunked(4).sumOf { (x0, y0, x1, y1) -> hypot((x1 - x0) * w, (y1 - y0) * h).toDouble() }

    @Test
    fun aRaggedAreaGetsOneCalmOutline() {
        // 100 x 80 pixels with teeth at the edges and holes in it, as the upsampling leaves them.
        val random = Random(1)
        val teeth = IntArray(1000) { random.nextInt(5) }
        val holes = List(12) { random.nextInt(112, 190) to random.nextInt(92, 160) }
        val m = map { x, y ->
            val inside = x in 100 + teeth[y] until 200 - teeth[300 + y] && y in 80 + teeth[500 + x] until 160 - teeth[600 + x]
            if (inside && holes.none { (hx, hy) -> x - hx in 0..4 && y - hy in 0..4 }) 65f else 25f
        }
        assertEquals(1, m.marks.size)
        val box = m.marks[0].box
        assertEquals(100f, box.left * w, 5f); assertEquals(200f, box.right * w, 5f)
        assertEquals(80f, box.top * h, 5f); assertEquals(160f, box.bottom * h, 5f)
        // Without the holes and most of the teeth: about once around it.
        assertTrue("${length(m.marks[0])}", length(m.marks[0]) in 310.0..370.0)
        assertEquals(1 + Severity.WARNING.code, m.levels[120 * w + 150].toInt())
        assertEquals(0, m.levels[40 * w + 40].toInt())
    }

    @Test
    fun piecesOfOneThingCountAsOne() {
        // The thermal camera's pixels are about 14 pixels wide here.
        val near = map { x, y -> if (y in 60 until 160 && (x in 100 until 130 || x in 142 until 180)) if (x < 130) 55f else 72f else 25f }
        assertEquals(1, near.marks.size)
        assertEquals(Severity.WARNING, near.marks[0].severity)
        assertEquals(72f, near.marks[0].peakC, 0f)
        assertEquals(100f, near.marks[0].box.left * w, 3f)
        assertEquals(180f, near.marks[0].box.right * w, 3f)
        assertTrue(near.overlap(0, Box(0.3f, 0.2f, 0.6f, 0.7f)).first > 0.95f)

        val apart = map { x, y -> if (y in 60 until 160 && (x in 100 until 130 || x in 160 until 200)) if (x < 130) 55f else 72f else 25f }
        assertEquals(listOf(Severity.WARNING, Severity.CAUTION), apart.marks.map { it.severity })
        assertEquals(listOf(72f, 55f), apart.marks.map { it.peakC })
        // Something cold beside something hot stays apart.
        val both = map { x, y -> if (y in 60 until 160 && x in 100 until 130) 55f else if (y in 60 until 160 && x in 132 until 160) 3f else 25f }
        assertEquals(listOf(Severity.CAUTION, Severity.COLD), both.marks.map { it.severity })
    }

    @Test
    fun theHotterPartHasItsOwnColor() {
        val pan = map { x, y -> if (y in 60 until 180 && x in 60 until 180) 95f else if (y in 110 until 130 && x in 180 until 300) 54f else 25f }
        assertEquals(1, pan.marks.size)
        assertEquals(Severity.CRITICAL, pan.marks[0].severity)
        assertEquals(1 + Severity.CRITICAL.code, pan.levels[120 * w + 120].toInt())
        assertEquals(1 + Severity.CAUTION.code, pan.levels[120 * w + 240].toInt())
    }

    @Test
    fun specksAndHarmlessPicturesStayUnmarked() {
        assertTrue(map { _, _ -> 30f }.marks.isEmpty())
        val speck = map { x, y -> if (x in 100..104 && y in 100..104) 80f else 25f }
        assertTrue(speck.marks.isEmpty())
        assertTrue(speck.levels.all { it.toInt() == 0 })
    }

    @Test
    fun reachesTheEdgeOfThePicture() {
        val m = map { x, y -> if (x < 60 && y < 90) 65f else 25f }
        assertEquals(1, m.marks.size)
        assertEquals(0f, m.marks[0].box.left, 0f)
        assertEquals(0f, m.marks[0].box.top, 0f)
        assertEquals(1 + Severity.WARNING.code, m.levels[0].toInt())
        assertTrue("${length(m.marks[0])}", length(m.marks[0]) in 130.0..155.0)        // two sides of it
    }
}
