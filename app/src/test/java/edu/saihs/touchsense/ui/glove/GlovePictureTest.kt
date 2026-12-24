package edu.saihs.touchsense.ui.glove

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.scene.Outside
import edu.saihs.touchsense.ui.components.Signs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the marks are drawn on the picture. */
class GlovePictureTest {
    private val lens = Lens(FusionCalib.Camera(640, 480, 554.0, 554.0, 319.5, 239.5, DoubleArray(5), true))      // without distortion

    @Test
    fun aFrameInTheLastCornerStaysOnThePicture() {
        // At many widths rounding puts the limits of the frame a hair the wrong way round. That once closed the app.
        for (w in 200..2400) for (inset in listOf(0f, 21f)) {
            val size = Size(w.toFloat(), (w * 3 / 4).toFloat())
            val r = rect(Box(1f, 1f, 1f, 1f), lens, size, inset)
            assertTrue("$size: $r", r.left > 0 && r.top > 0 && r.right > r.left && r.bottom > r.top && r.right < size.width && r.bottom < size.height)
        }
        // A window smaller than the margins: nothing useful to draw, but no reason to close the app.
        rect(Box(0f, 0f, 1f, 1f), lens, Size(40f, 30f), 21f)
    }

    @Test
    fun aFrameInTheMiddleIsWhereTheObjectIs() =
        assertEquals(Rect(100f, 75f, 300f, 225f), rect(Box(0.25f, 0.25f, 0.75f, 0.75f), lens, Size(400f, 300f)))

    @Test
    fun theArrowPointsToTheDangerOutside() {
        fun sign(x: Float, y: Float) = arrow(Outside(Severity.WARNING, 80f, x, y))
        assertEquals(Signs.left, sign(0f, 0.7f))
        assertEquals(Signs.right, sign(1f, 0.3f))
        assertEquals(Signs.up, sign(0.6f, 0f))
        assertEquals(Signs.down, sign(0.4f, 1f))
        // Rounding can leave the place on the edge a hair inside the picture.
        assertEquals(Signs.left, sign(2.9802322e-8f, 0.219f))
        assertEquals(Signs.up, sign(0.219f, 2.9802322e-8f))
        assertEquals(Signs.right, sign(0.99999994f, 0.219f))
    }
}
