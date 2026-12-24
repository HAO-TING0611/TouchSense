package edu.saihs.touchsense.ui.glove

import androidx.compose.ui.geometry.Offset
import edu.saihs.touchsense.model.Motor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The model that comes with the app, and finding its parts on the screen. */
class GloveModelTest {
    private val model = GloveModel(File("src/main/res/raw/glove.bin").readBytes())
    private val width = 1000f
    private val height = 800f

    private fun piece(id: String) = model.pieces.first { it.id == id }

    @Test
    fun everyPartIsThere() {
        val ids = model.pieces.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (part in Part.entries) for (id in part.pieces) assertTrue("$part needs $id", id in ids)
        assertTrue(CHOICES.all { it.pieces.isNotEmpty() })
        assertTrue("what the rest of the app can't choose has no piece", (Part.entries - CHOICES.toSet()).all { it.pieces.isEmpty() })
    }

    @Test
    fun theFileIsWhole() {
        val last = model.pieces.maxOf { it.corners.first + it.corners.count }
        assertEquals(model.corners.capacity(), last * 2)
        assertEquals(model.edges.capacity(), model.pieces.maxOf { it.edges.first + it.edges.count } * GloveModel.EDGE)
        assertEquals(model.curves.capacity(), model.pieces.maxOf { it.curves.first + it.curves.count } * GloveModel.CURVE)
        assertTrue("small enough for a phone", last / 3 < 50_000)
    }

    @Test
    fun theWholeGloveIsInView() {
        val camera = ModelCamera(WHOLE_GLOVE, width, height)
        // The straps go on past the edge.
        for (p in model.pieces.filter { !it.id.startsWith("strap") && it.id != "arm" }) {
            val box = camera.box(p, 0f)
            assertTrue("${p.id} $box", box.left > 0 && box.right < width && box.top > 0 && box.bottom < height)
        }
        // The fingers are in front, so the sensors are lower on the screen than the battery behind them.
        assertTrue(camera.place(piece("camera").middle).y > camera.place(piece("cell").middle).y)
    }

    @Test
    fun aChosenPartIsInTheMiddle() {
        for (part in CHOICES) {
            val camera = ModelCamera(model.lookAt(part), width, height)
            val boxes = model.piecesOf(part).map { camera.box(it, 1f) }
            val x = (boxes.minOf { it.left } + boxes.maxOf { it.right }) / 2
            val y = (boxes.minOf { it.top } + boxes.maxOf { it.bottom }) / 2
            assertEquals("$part", width / 2, x, 60f)
            assertEquals("$part", height / 2, y, 60f)
            assertTrue("$part fills the view", boxes.maxOf { it.bottom } - boxes.minOf { it.top } > height * 0.18f)
        }
    }

    @Test
    fun theCheckFitsOnASmallPhone() {
        val (w, h) = NARROW to CHECK_HEIGHT.value
        for ((look, open) in listOf(GLOVE_CLOSED to 0f, GLOVE_APART to 1f)) for (p in model.pieces.filter { !it.id.startsWith("strap") && it.id != "arm" }) {
            val box = ModelCamera(look, w, h).box(p, open)
            assertTrue("${p.id} $box", box.left > 0 && box.right < w && box.top > 0 && box.bottom < h)
        }
        // One can tell the marks on the closed glove apart.
        val marks = (CHOICES - Part.MOTORS).associateWith { ModelCamera(GLOVE_CLOSED, w, h).middleOf(model.piecesOf(it)) { 0f } }
        for ((a, p) in marks) for ((b, q) in marks) if (a != b) assertTrue("$a and $b are ${(p - q).getDistance()} dp apart", (p - q).getDistance() > MARK.value)
    }

    @Test
    fun everyMotorIsASwitchOfItsOwn() {
        val (w, h) = NARROW to WORN_HEIGHT.value
        val at = model.motorsOn(ModelCamera(FROM_THE_ARM, w, h))
        assertEquals(Motor.entries.toSet(), at.keys)
        for ((m, p) in at) {
            assertTrue("$m $p", p.x > SWITCH.value / 2 && p.x < w - SWITCH.value / 2 && p.y > SWITCH.value / 2 && p.y < h - SWITCH.value / 2)
            for ((o, q) in at) if (o != m) assertTrue("$m and $o are ${(p - q).getDistance()} dp apart", (p - q).getDistance() > SWITCH.value)
        }
        // As on one's own right hand.
        assertEquals(Motor.LEFT, at.minBy { it.value.x }.key)
        assertEquals(Motor.RIGHT, at.maxBy { it.value.x }.key)
        assertEquals(Motor.FRONT, at.minBy { it.value.y }.key)
        assertEquals(Motor.BACK, at.maxBy { it.value.y }.key)
    }

    @Test
    fun aFingerFindsThePart() {
        val camera = ModelCamera(WHOLE_GLOVE, width, height)
        for (part in listOf(Part.BATTERY, Part.THERMAL, Part.DISTANCE, Part.CAMERA)) assertEquals(part, model.partAt(camera.place(piece(part.pieces.first()).middle), camera, 0f, 20f))
        assertNull(model.partAt(Offset(5f, 5f), camera, 0f, 20f))
        // Taken apart nothing hides anything any more.
        val open = ModelCamera(WHOLE_GLOVE, width, height)
        for (part in CHOICES) assertTrue("$part", model.piecesOf(part).any { model.partAt(open.place(it.middle + it.move), open, 1f, 0f) == part })
    }

    private companion object {
        /** A card on a phone 360 dp wide. */
        const val NARROW = 320f
    }
}
