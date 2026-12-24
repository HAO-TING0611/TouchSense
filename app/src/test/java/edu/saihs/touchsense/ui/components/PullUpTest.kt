package edu.saihs.touchsense.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A swipe up at the end of a page leads on to the next one, but only when it is meant to. */
class PullUpTest {
    private var opened = 0
    private var ready = true
    private var atEnd = true
    private val pull = PullUp(ScrollState(0), trigger = 100f, flick = 600f, { ready }, { atEnd }) { opened++ }

    /** The finger moves by [dy], up is negative; the page scrolls [scrolls] of it. */
    private fun move(dy: Float, scrolls: Float = 0f) {
        val taken = pull.onPreScroll(Offset(0f, dy), NestedScrollSource.UserInput).y
        pull.onPostScroll(Offset(0f, scrolls), Offset(0f, dy - taken - scrolls), NestedScrollSource.UserInput)
    }

    private fun letGo(speed: Float = 0f) = runBlocking(Frames) { withTimeoutOrNull(300) { pull.onPreFling(Velocity(0f, speed)) } }

    private object Frames : MonotonicFrameClock {
        private var now = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            yield()
            now += 16_000_000
            return onFrame(now)
        }
    }

    @Test
    fun farEnough() {
        move(-60f)
        assertFalse(pull.armed)
        assertEquals(0.6f, pull.progress, 0.001f)
        move(-60f)
        assertTrue(pull.armed)
        assertEquals(0, opened)
        letGo()
        assertEquals(1, opened)
    }

    @Test
    fun aFlickIsEnough() {
        move(-30f)
        letGo(-900f)
        assertEquals(1, opened)
    }

    @Test
    fun notFarEnough() {
        move(-60f)
        letGo(-100f)
        assertEquals(0, opened)
        assertEquals(0f, pull.lift, 0f)
    }

    @Test
    fun backDownTakesItBack() {
        move(-120f)
        move(80f)
        assertEquals(0.4f, pull.progress, 0.001f)
        letGo()
        assertEquals(0, opened)
    }

    @Test
    fun nothingWhileTheAlertsAreFolded() {
        ready = false
        move(-300f)
        assertEquals(0f, pull.lift, 0f)
        letGo(-3000f)
        assertEquals(0, opened)
    }

    @Test
    fun aSwipeThatScrollsStopsAtTheEnd() {
        atEnd = false
        move(-300f, scrolls = -180f)
        letGo(-3000f)
        assertEquals(0, opened)
        // The next one starts at the end.
        atEnd = true
        move(-120f)
        letGo()
        assertEquals(1, opened)
    }

    @Test
    fun onlyTheStartOfASwipeDecides() {
        ready = false
        move(-10f)
        ready = true
        move(-300f)
        letGo(-3000f)
        assertEquals(0, opened)
    }
}
