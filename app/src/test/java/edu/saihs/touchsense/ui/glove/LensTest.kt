package edu.saihs.touchsense.ui.glove

import edu.saihs.touchsense.fusion.FusionCalib
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class LensTest {
    private val bundled = FusionCalib.parse(File("src/main/assets/fusion_calib.json").readText()).camera

    @Test
    fun aLensWithoutDistortionChangesNothing() {
        val lens = Lens(FusionCalib.Camera(640, 480, 554.0, 554.0, 319.5, 239.5, DoubleArray(5), true))
        assertEquals(1f, lens.zoom, 0f)
        for (r in 0..Lens.ROWS) for (c in 0..Lens.COLUMNS) {
            val i = (r * (Lens.COLUMNS + 1) + c) * 2
            assertEquals(c / Lens.COLUMNS.toFloat(), lens.grid[i], 1e-4f)
            assertEquals(r / Lens.ROWS.toFloat(), lens.grid[i + 1], 1e-4f)
        }
    }

    @Test
    fun theStraightenedPictureOfTheMeasuredCameraLeavesNoEmptyEdge() {
        val lens = Lens(bundled)
        println("zoom ${lens.zoom}")
        assertTrue("${lens.zoom}", lens.zoom in 1f..1.15f)
        fun point(c: Int, r: Int) = ((r * (Lens.COLUMNS + 1) + c) * 2).let { lens.grid[it] to lens.grid[it + 1] }
        for (r in 0..Lens.ROWS) {
            assertTrue("row $r", point(0, r).first <= 0.002f && point(Lens.COLUMNS, r).first >= 0.998f)
        }
        for (c in 0..Lens.COLUMNS) {
            assertTrue("column $c", point(c, 0).second <= 0.002f && point(c, Lens.ROWS).second >= 0.998f)
        }
    }

    @Test
    fun marksStayWithThePictureUnderThem() {
        // A point of the camera's picture lands where the grid says; a mark there goes through place() alone.
        val lens = Lens(bundled)
        val i = (6 * (Lens.COLUMNS + 1) + 8) * 2      // the middle, where the lens distorts least
        assertTrue(abs(lens.grid[i] - 0.5f) < 0.01f && abs(lens.grid[i + 1] - 0.5f) < 0.01f)
        assertEquals(0.5f, lens.place(0.5f), 0f)
        assertEquals(0.5f + 0.25f * lens.zoom, lens.place(0.75f), 1e-6f)
    }
}
