package edu.saihs.touchsense.ui.developer

import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.GloveProtocol.TestResult
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.developer.MotorTest.Phase
import org.junit.Assert.assertEquals
import org.junit.Test

class MotorTestTest {
    private val waiting = MotorTest(Motor.FINGER_LEFT, Phase.WAITING)   // motor 4
    private fun running(motor: Int) = TestResult(GloveProtocol.TEST_MOTOR, GloveProtocol.VERDICT_RUNNING, motor shl 8 or 200)
    private val finished = TestResult(GloveProtocol.TEST_MOTOR, GloveProtocol.VERDICT_LOOK)
    private val stopped = TestResult(GloveProtocol.TEST_MOTOR, 4, text = "why")

    @Test
    fun buzzesThenAsksTheWearer() {
        val buzzing = waiting.after(running(4))
        assertEquals(Phase.BUZZING, buzzing.phase)
        assertEquals(Phase.DONE, buzzing.after(finished).phase)
    }

    @Test
    fun skipsTheMotorBeforeIt() {
        assertEquals(waiting, waiting.after(running(1)).after(stopped).after(finished))
        assertEquals(Phase.BUZZING, waiting.after(stopped).after(running(4)).phase)
    }

    @Test
    fun showsWhyItDidNotRun() {
        val refused = waiting.after(TestResult(GloveProtocol.TEST_MOTOR, GloveProtocol.VERDICT_REJECTED, text = "why"))
        assertEquals(Phase.STOPPED to "why", refused.phase to refused.reason)
        assertEquals(Phase.STOPPED to "why", waiting.after(running(4)).after(stopped).let { it.phase to it.reason })
    }

    @Test
    fun ignoresOtherTestsAndLateMessages() {
        assertEquals(waiting, waiting.after(TestResult(GloveProtocol.TEST_ALL, GloveProtocol.VERDICT_REJECTED)))
        val done = waiting.after(running(4)).after(finished)
        assertEquals(done, done.after(stopped))
    }
}
