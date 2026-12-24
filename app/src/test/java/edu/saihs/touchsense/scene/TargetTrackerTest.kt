package edu.saihs.touchsense.scene

import edu.saihs.touchsense.model.Thing
import edu.saihs.touchsense.vision.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TargetTrackerTest {
    private val left = Box(0.1f, 0.3f, 0.3f, 0.6f)
    private val right = Box(0.6f, 0.3f, 0.8f, 0.6f)
    private fun seen(box: Box, score: Float, thing: Thing? = null, confidence: Float = 0.6f) = Candidate(thing, confidence, box, 300, true, score)

    @Test
    fun doesNotJumpForASinglePicture() {
        val tracker = TargetTracker()
        fun next(l: Float, r: Float, t: Double) = tracker.next(listOf(seen(left, l), seen(right, r)), t)!!.box
        assertEquals(left, next(0.1f, 0.5f, 0.0))
        assertEquals(left, next(0.5f, 0.1f, 0.1))       // the other one is likelier for one picture
        assertEquals(left, next(0.1f, 0.5f, 0.2))
        assertEquals(left, next(0.5f, 0.1f, 0.3))
        assertEquals(right, next(0.5f, 0.1f, 0.4))      // twice in a row: the hand moved on
    }

    @Test
    fun aSlowVideoSwitchesAtOnce() {
        val tracker = TargetTracker()
        tracker.next(listOf(seen(left, 0.1f), seen(right, 0.5f)), 0.0)
        assertEquals(right, tracker.next(listOf(seen(left, 0.5f), seen(right, 0.1f)), 1.0)!!.box)
    }

    @Test
    fun keepsTheNameSteady() {
        val tracker = TargetTracker()
        var t = 0.0
        fun name(thing: Thing?, confidence: Float = 0.6f): Thing? { t += 0.1; return tracker.next(listOf(seen(left, 0.1f, thing, confidence)), t)!!.thing }
        assertEquals(Thing.CUP, name(Thing.CUP))
        assertEquals(Thing.CUP, name(Thing.CUP))
        assertEquals(Thing.CUP, name(Thing.BOWL))       // one picture says otherwise
        assertEquals(Thing.CUP, name(null))             // one doesn't know
        assertEquals(Thing.CUP, name(Thing.CUP))
        repeat(4) { name(Thing.BOWL) }
        assertEquals(Thing.BOWL, name(Thing.BOWL))
        repeat(8) { name(null) }
        assertNull(name(null))
    }

    @Test
    fun forgetsWhatIsGone() {
        val tracker = TargetTracker()
        assertEquals(Thing.CUP, tracker.next(listOf(seen(left, 0.1f, Thing.CUP)), 0.0)!!.thing)
        assertEquals(left, tracker.next(emptyList(), 0.1)!!.box)        // missing once
        assertNull(tracker.next(emptyList(), 0.2))
        assertNull(tracker.next(listOf(seen(left, 0.1f)), 0.3)!!.thing)
    }

    @Test
    fun missingOnceDoesNotMoveTheFrame() {
        fun tracker() = TargetTracker().also { it.next(listOf(seen(left, 0.1f), seen(right, 0.5f)), 0.0) }
        fun other(mm: Int?) = listOf(Candidate(null, 0f, right, mm, true, 0.1f))
        tracker().let {
            assertEquals(left, it.next(other(320), 0.1)!!.box)
            assertEquals(right, it.next(other(320), 0.2)!!.box)
        }
        assertEquals(left, tracker().next(other(null), 0.1)!!.box)
        // Something nearer gets it at once, and so does anything when the pictures come slowly.
        assertEquals(right, tracker().next(other(150), 0.1)!!.box)
        assertEquals(right, tracker().next(other(320), 1.0)!!.box)
    }
}
