package edu.saihs.touchsense.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalTest {
    private val log = SignalLog()

    /** [seconds] of heartbeats, 5 a second, all with [dbm]. */
    private fun hear(dbm: Int, from: Long, seconds: Int): Signal? {
        var last: Signal? = null
        for (i in 0 until seconds * 5) last = log.heard(dbm, from + i * 200)
        return last
    }

    @Test
    fun bars() {
        for ((dbm, bars) in listOf(-39 to 4, -55 to 4, -56 to 3, -66 to 3, -67 to 2, -75 to 2)) assertEquals("$dbm", bars, Signal(dbm, weak = false).bars)
        assertEquals(1, Signal(-78, weak = true).bars)
    }

    @Test
    fun unknownStaysUnknown() = assertNull(log.heard(null, 0))

    @Test
    fun oneBadValueIsNotAWeakSignal() {
        hear(-60, 0, 5)
        val after = log.heard(-90, 5_000)!!
        assertFalse(after.weak)
        assertTrue("${after.dbm}", after.dbm in -64..-60)
    }

    @Test
    fun weakEndsOnlyWithAClearlyBetterOne() {
        assertFalse(hear(-74, 0, 20)!!.weak)
        assertTrue(hear(-78, 20_000, 20)!!.weak)
        assertTrue("just above the limit", hear(-74, 40_000, 20)!!.weak)
        assertFalse(hear(-69, 60_000, 20)!!.weak)
    }

    @Test
    fun aNewLinkBeginsAnew() {
        hear(-80, 0, 10)
        log.lost(10_000)
        assertEquals(Signal(-50, weak = false), log.heard(-50, 12_000))
    }

    @Test
    fun theTraceHasGapsWhereNothingWasHeard() {
        hear(-50, 0, 10)
        log.lost(10_000)
        hear(-60, 15_000, 5)
        val trace = log.trace(20, now = 19_900)
        assertEquals(20, trace.size)
        assertEquals(List(10) { -50 }, trace.take(10))
        assertTrue("$trace", trace.subList(11, 15).all { it == null })
        assertEquals(List(5) { -60 }, trace.takeLast(5))
        assertEquals(1, log.drops(19_900))
        assertEquals("forgotten after ten minutes", 0, log.drops(10_001 + SignalLog.KEEP_MS))
    }

    @Test
    fun forAnotherGlove() {
        hear(-50, 0, 3)
        log.lost(3_000)
        log.clear()
        assertEquals(0, log.drops(3_100))
        assertTrue(log.trace(10, 3_100).all { it == null })
    }
}
