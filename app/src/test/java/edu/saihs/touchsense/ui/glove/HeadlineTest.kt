package edu.saihs.touchsense.ui.glove

import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.SharpState
import edu.saihs.touchsense.model.SharpStatus
import edu.saihs.touchsense.model.Thing
import edu.saihs.touchsense.scene.Scene
import edu.saihs.touchsense.scene.SharpMark
import edu.saihs.touchsense.scene.Target
import edu.saihs.touchsense.ui.components.SampleData
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the main card says first, and how long a problem has to last until a notice says so. */
class HeadlineTest {
    private val calm = SampleData.status       // 34 °C, levels 50 / 60 / 90 and 5
    private val box = Box(0.2f, 0.2f, 0.5f, 0.5f)
    private fun glove(hot: Float = 34f, cold: Float = 21f, sharp: Hazard? = null, on: Set<GloveFunction> = GloveFunction.entries.toSet(), sensorOk: Boolean = true) = GloveState(
        ConnectionState.Connected, calm.copy(sensorOk = sensorOk, peakLeftC = hot, coldestC = cold), on, SharpStatus(SharpState.WATCHING, seen = sharp),
    )

    @Test
    fun allIsWell() {
        val h = headline(glove(), Scene(null, emptyList(), emptyList(), null))
        assertNull(h.severity)
        assertNull(h.sharp)
        assertEquals(34f, h.tempC!!, 0f)
    }

    @Test
    fun followsTheGlovesOwnLevels() {
        for ((hot, level) in listOf(49.9f to null, 50f to Severity.CAUTION, 60f to Severity.WARNING, 90f to Severity.CRITICAL)) assertEquals("$hot", level, headline(glove(hot), null).severity)
        val cold = headline(glove(cold = 4f), null)
        assertEquals(Severity.COLD, cold.severity)
        assertEquals("the coldest spot is the danger", 4f, cold.tempC!!, 0f)
    }

    @Test
    fun lateDistancesDontMeanFreeSpace() {
        val free = glove()
        assertEquals("nothing is near", R.string.nothing_within, whereNearest(free))
        assertEquals("nobody knows", R.string.distance_late, whereNearest(free.copy(distanceLate = true)))
        assertEquals(R.string.no_distance, whereNearest(free.copy(status = calm.copy(distanceOk = false), distanceLate = true)))
        assertEquals(Direction.LEFT.labelRes, whereNearest(free.copy(nearestCm = 23, direction = Direction.LEFT)))
    }

    @Test
    fun theHandFeelsOnlyMotorsThatAreOn() {
        fun felt(pattern: Int, motors: Int) = glove(hot = 40f).let { g -> feltNow(g.copy(status = g.status!!.copy(pattern = pattern, motors = motors)), headline(g, null))!!.buzz.map { it.motors } }
        val (left, right, back) = listOf(Motor.LEFT.mask, Motor.RIGHT.mask, Motor.BACK.mask)
        assertEquals("low battery", listOf(left or right), felt(0x13, Motor.ALL).distinct())
        assertEquals("no recognition", listOf(left, back, right), felt(0x11, Motor.ALL))
        assertEquals("the same with the back one switched off", listOf(left, left or right, right), felt(0x11, Motor.ALL and back.inv()))
        assertEquals("warm on the left", listOf(left), felt(0x02, Motor.ALL).distinct())
        assertEquals("danger", setOf(Motor.ALL), felt(0x20, Motor.ALL).toSet())
        assertEquals("one of the four is off", setOf(Motor.ALL and right.inv()), felt(0x20, Motor.ALL and right.inv()).toSet())
    }

    @Test
    fun aSharpObjectComesBeforeAWarmOne() {
        val h = headline(glove(hot = 65f, sharp = Hazard.SCISSORS), null)
        assertEquals(Severity.SHARP, h.severity)
        assertEquals(Hazard.SCISSORS.labelRes, h.sharp)
        assertEquals("the temperature is not lost", Severity.WARNING, h.level)
    }

    @Test
    fun whatBurnsAtATouchComesFirst() {
        val h = headline(glove(hot = 95f, sharp = Hazard.SCISSORS), null)
        assertEquals(Severity.CRITICAL, h.severity)
        assertEquals("the sharp object is not lost", Hazard.SCISSORS.labelRes, h.sharp)
    }

    @Test
    fun namesTheSharpObjectAsExactlyAsThePicture() {
        val thing = Thing.entries.first { it.labelRes != Hazard.SCISSORS.labelRes }
        val scene = Scene(Target(thing, box, 200, nearest = true, hazard = Hazard.SCISSORS), emptyList(), emptyList(), null)
        assertEquals(thing.labelRes, headline(glove(), scene).sharp)
        val beside = Scene(null, emptyList(), listOf(SharpMark(Hazard.SCISSORS, null, box)), null)
        assertEquals(Hazard.SCISSORS.labelRes, headline(glove(), beside).sharp)
    }

    @Test
    fun switchedOffMeansNotShown() {
        val scene = Scene(null, emptyList(), listOf(SharpMark(Hazard.SCISSORS, null, box)), null)
        assertNull("a picture from before it was switched off", headline(glove(on = setOf(GloveFunction.TEMPERATURE)).copy(sharp = null), scene).severity)
    }

    @Test
    fun withoutTheThermalSensorThereIsNoTemperature() {
        val h = headline(glove(hot = 95f, sensorOk = false), null)
        assertNull(h.severity)
        assertNull(h.tempC)
    }

    // ------------------------------------------------ Notices

    /** The share of the time in which the notice is shown, when each second is [lateMs] of LATE and the rest WATCHING. */
    private fun shownWith(lateMs: Long): Double {
        val lasting = LastingProblem(3_000)
        val shown = (0L until 60).flatMap { s -> listOf(lasting.next(SharpState.LATE, s * 1000), lasting.next(SharpState.WATCHING, s * 1000 + lateMs)) }
        return shown.drop(60).count { it == SharpState.LATE } / 60.0
    }

    @Test
    fun aShortInterruptionIsNotShownButAPoorLinkIs() {
        assertEquals("late for 0.3 s of every second", 0.0, shownWith(300), 0.0)
        assertEquals("late for 0.7 s of every second", 1.0, shownWith(700), 0.0)
    }

    @Test
    fun aProblemIsShownAfterThreeSecondsAndGoesWhenItWorksAgain() {
        val lasting = LastingProblem(3_000)
        assertNull(lasting.next(SharpState.NO_VIDEO, 10_000))
        assertEquals(3_000L, lasting.changesInMs)
        assertNull(lasting.next(SharpState.NO_VIDEO, 12_999))
        assertEquals(SharpState.NO_VIDEO, lasting.next(SharpState.NO_VIDEO, 13_000))
        assertNull(lasting.changesInMs)
        assertEquals("the newest reason", SharpState.TOO_DARK, lasting.next(SharpState.TOO_DARK, 20_000))
        assertEquals(SharpState.TOO_DARK, lasting.next(SharpState.WATCHING, 21_000))
        assertEquals(3_000L, lasting.changesInMs)
        assertNull(lasting.next(SharpState.WATCHING, 24_000))
    }

    @Test
    fun aNoticeThatThereIsNoPictureGoesWithTheNextOne() {
        val lasting = LastingProblem(3_000)
        lasting.next(SharpState.NO_VIDEO, 0)
        assertEquals(SharpState.NO_VIDEO, lasting.next(SharpState.NO_VIDEO, 8_000))
        assertNull(lasting.next(SharpState.STARTING, 8_100))
        assertNull(lasting.changesInMs)
        // Pictures come again, but too slowly: that is the reason now.
        lasting.next(SharpState.NO_VIDEO, 10_000)
        assertEquals(SharpState.NO_VIDEO, lasting.next(SharpState.NO_VIDEO, 14_000))
        assertEquals(SharpState.LATE, lasting.next(SharpState.LATE, 14_100))
    }

    @Test
    fun switchingItOffClearsTheNotice() {
        val lasting = LastingProblem(3_000)
        lasting.next(SharpState.BROKEN, 0)
        assertEquals(SharpState.BROKEN, lasting.next(SharpState.BROKEN, 5_000))
        assertNull(lasting.next(null, 5_001))
        assertNull(lasting.changesInMs)
        assertNull(lasting.next(SharpState.STARTING, 6_000))
    }

    @Test
    fun theNoticeComesWithoutANewState() = runBlocking {
        val states = flow { emit(SharpStatus(SharpState.WATCHING)); emit(SharpStatus(SharpState.NO_VIDEO)); delay(400); emit(null) }
        assertEquals(listOf(null, SharpState.NO_VIDEO, null), states.lastingProblem(calmMs = 200).toList())
    }

    @Test
    fun aBreakOfTheLinkDoesNotEndIt() = runBlocking {
        val back = flow { emit(ConnectionState.Connected); emit(ConnectionState.Connecting); delay(50); emit(ConnectionState.Connected); delay(300) }
        assertEquals(listOf(true), back.lately(ms = 200).toList())
        val gone = flow { emit(ConnectionState.Connecting); emit(ConnectionState.Connected); delay(10); emit(ConnectionState.Disconnected); delay(400) }
        assertEquals(listOf(false, true, false), gone.lately(ms = 100).toList())
        val forgotten = flow { emit(ConnectionState.Connected); delay(10); emit(ConnectionState.NoDevice); delay(10) }
        assertEquals("the user ended it", listOf(true, false), forgotten.lately(ms = 60_000).toList())
    }
}
