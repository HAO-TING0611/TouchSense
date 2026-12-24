package edu.saihs.touchsense.ui.developer

import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.link.Heat
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.model.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SensorViewTest {
    private fun heat(t: Int = 2500) = Heat(ShortArray(Heat.PIXELS) { (if (it == 0) 2000 else t).toShort() })
    private fun distance() = Distance(IntArray(64), null, Direction.AHEAD)
    private val first = heat()

    @Test
    fun countsEachImageOnce() {
        val near = distance()
        var s = SensorViewState().next(true, first, null, 1_000)
        assertEquals("one image has no rate yet", 0f, s.fps, 0f)
        s = s.next(true, heat(), null, 1_250)
        assertEquals(4f, s.fps, 0.01f)
        s = s.next(true, s.heat, near, 1_300)
        assertEquals("only the distance is new", 4f, s.fps, 0.01f)
        assertSame(near, s.distance)
    }

    @Test
    fun theDistancesGoOnWithoutTheThermalCamera() {
        val near = distance()
        val s = SensorViewState().next(true, first, null, 1_000).next(true, heat(), null, 1_250).next(true, null, near, 3_300)
        assertEquals(0f, s.fps, 0f)
        assertEquals("the last image stays", 25f, s.maxC, 0f)
        assertSame(near, s.distance)
        assertEquals("a gap is not a slow image", 0f, s.next(true, heat(), near, 9_000).fps, 0f)
    }

    @Test
    fun theRateBeginsAnewWhenThePageComesBack() {
        val back = SensorViewState().next(true, first, null, 1_000).next(true, heat(), null, 1_250).next(true, heat(), null, 61_250)
        assertEquals("the time away is not the time between two images", 0f, back.fps, 0f)
        assertEquals(4f, back.next(true, heat(), null, 61_500).fps, 0.01f)
    }

    @Test
    fun nothingStaysWithoutALink() {
        val s = SensorViewState().next(true, first, distance(), 1_000).next(false, null, null, 1_100)
        assertEquals(SensorViewState(linked = false), s)
        assertNull(s.frame)
    }

    @Test
    fun saysWhyThereIsNoImage() {
        assertEquals(R.string.connect_to_view, whyNoImage(false, null))
        assertEquals("the reason why there is no link stands elsewhere", R.string.connect_to_view, whyNoImage(false, LinkProblem.HOTSPOT_NOT_JOINED))
        assertEquals(R.string.sensor_waiting, whyNoImage(true, null))
        assertEquals(R.string.sensor_no_camera, whyNoImage(true, LinkProblem.NO_THERMAL))
        assertEquals("a test stops the camera, but it is there", R.string.fault_testing, whyNoImage(true, LinkProblem.TESTING))
    }

    @Test
    fun readsTheNumbersFromTheImage() {
        val s = SensorViewState(heat = heat(3000))
        assertEquals(20f, s.minC, 0f)
        assertEquals(30f, s.maxC, 0f)
        assertEquals(30f, s.centerC, 0f)
        assertEquals(29.99f, s.avgC, 0.01f)
    }
}
