package edu.saihs.touchsense.ui.glove

import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.LastLink
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.link.Signal
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.SharpState
import edu.saihs.touchsense.model.SharpStatus
import edu.saihs.touchsense.ui.components.SampleData
import org.junit.Assert.assertEquals
import org.junit.Test

class FaultsTest {
    private val fine = SampleData.status
    private val g = GloveState(ConnectionState.Connected, fine, GloveFunction.entries.toSet(), SharpStatus(SharpState.WATCHING))
    private val onlyTemperature = g.copy(functions = setOf(GloveFunction.TEMPERATURE), sharp = null)
    private val live = GloveVideo.Live("p", 0)

    private fun check(expected: List<Fault>, g: GloveState, video: GloveVideo<*>? = live) = assertEquals(expected, faultsOf(g, video))

    @Test
    fun nothingToSay() {
        check(emptyList(), g)
        check(emptyList(), g, GloveVideo.Waiting)
        check(emptyList(), g, null)
        check(emptyList(), g.copy(status = null))
        check(emptyList(), g.copy(connection = ConnectionState.Disconnected, problem = LinkProblem.NO_SENSOR_BOARD), null)
    }

    @Test
    fun theReasonAndNotItsConsequences() {
        val cameraOff = g.copy(status = fine.copy(cameraOff = true), sharpProblem = SharpState.NO_VIDEO)
        check(listOf(Fault.CAMERA_OFF), cameraOff, GloveVideo.Lost)
        check(listOf(Fault.THERMAL_OFF), cameraOff.copy(status = fine.copy(cameraOff = true, thermalOff = true, sensorOk = false)), GloveVideo.Lost)
        check(listOf(Fault.NO_SENSOR_BOARD), g.copy(status = fine.copy(sensorOk = false, distanceOk = false), problem = LinkProblem.NO_SENSOR_BOARD))
    }

    @Test
    fun picturesThatDoNotCome() {
        check(listOf(Fault.NO_PICTURE), g, GloveVideo.Lost)
        check(listOf(Fault.NO_PICTURE), onlyTemperature, GloveVideo.Lost)
        check(listOf(Fault.TOO_SLOW), g.copy(sharpProblem = SharpState.LATE))
        check(listOf(Fault.TOO_DARK), g.copy(sharpProblem = SharpState.TOO_DARK))
        check(listOf(Fault.NO_RECOGNITION), g.copy(sharpProblem = SharpState.BROKEN))
    }

    @Test
    fun aWeakSignalExplainsThem() {
        val weak = g.copy(weakSignal = true, signalBars = 1)
        check(listOf(Fault.WEAK_SIGNAL), weak)
        check(listOf(Fault.WEAK_SIGNAL), weak, GloveVideo.Lost)
        check(listOf(Fault.WEAK_SIGNAL), weak.copy(sharpProblem = SharpState.LATE))
        check(listOf(Fault.NO_THERMAL, Fault.WEAK_SIGNAL), weak.copy(status = fine.copy(sensorOk = false)))
    }

    @Test
    fun onlyWhatTheHandWouldMiss() {
        val noCamera = onlyTemperature.copy(status = fine.copy(cameraOk = false, displayOk = false, fuelGaugeOk = false))
        check(emptyList(), noCamera, GloveVideo.Hidden)
        check(listOf(Fault.NO_CAMERA), noCamera, GloveVideo.Lost)
        check(listOf(Fault.NO_CAMERA, Fault.NO_FUEL_GAUGE, Fault.NO_DISPLAY), noCamera, null)
    }

    @Test
    fun whyTheLinkBroke() {
        fun why(dbm: Int?, weak: Boolean, battery: Int?, problem: LinkProblem? = null) =
            whyOffline(GloveState(ConnectionState.Disconnected, last = LastLink(dbm?.let { Signal(it, weak) }, battery), problem = problem))
        assertEquals(R.string.lost_weak, why(-80, true, 60))
        assertEquals(R.string.lost_fine, why(-50, false, 60))
        assertEquals("it switched itself off", R.string.lost_battery, why(-80, true, 5))
        assertEquals("nothing known", R.string.offline_body, why(null, false, 60))
        assertEquals("the hotspot is gone because the glove is", R.string.lost_weak, why(-80, true, 60, LinkProblem.HOTSPOT_NOT_JOINED))
        assertEquals(LinkProblem.NO_PERMISSION.textRes, why(-80, true, 60, LinkProblem.NO_PERMISSION))
        assertEquals("never linked", LinkProblem.HOTSPOT_NOT_JOINED.textRes, whyOffline(GloveState(problem = LinkProblem.HOTSPOT_NOT_JOINED)))
        assertEquals(R.string.offline_body, whyOffline(GloveState()))
    }
}
