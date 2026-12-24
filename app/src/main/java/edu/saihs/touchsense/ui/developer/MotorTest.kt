package edu.saihs.touchsense.ui.developer

import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.model.Motor

/** Testing one motor at a time. The glove can't feel whether a motor moves, so [Phase.DONE] asks the wearer. */
data class MotorTest(
    val motor: Motor? = null,
    val phase: Phase = Phase.IDLE,
    /** Why the glove refused or stopped; written by the glove in Chinese. */
    val reason: String = "",
) {
    enum class Phase { IDLE, WAITING, BUZZING, DONE, STOPPED, NO_ANSWER }

    val busy get() = phase == Phase.WAITING || phase == Phase.BUZZING

    /**
     * The next state after a message from the glove. Starting a motor stops the one before it, so while waiting for
     * a new motor to start, messages about the previous one are skipped.
     */
    fun after(r: GloveProtocol.TestResult): MotorTest = when {
        r.item != GloveProtocol.TEST_MOTOR || !busy -> this
        r.verdict == GloveProtocol.VERDICT_RUNNING -> if (r.value shr 8 == (motor?.bit ?: -1) + 1) copy(phase = Phase.BUZZING) else this
        r.verdict == GloveProtocol.VERDICT_REJECTED -> copy(phase = Phase.STOPPED, reason = r.text)
        phase == Phase.WAITING -> this
        r.verdict == GloveProtocol.VERDICT_LOOK -> copy(phase = Phase.DONE)
        else -> copy(phase = Phase.STOPPED, reason = r.text)
    }
}
