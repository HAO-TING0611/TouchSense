package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import kotlin.math.roundToInt

/** The app's critical level in °C x100: the user's own, but always above the glove's [warning] level, which another phone may have raised. */
internal fun criticalLevel(ownC: Float, warning: Int) = maxOf((ownC * 100).roundToInt(), warning + 100)

/**
 * Turns the glove's temperature warnings into entries for the alert history. The glove knows two
 * levels (caution and warning); critical is reached when the picture gets that hot during a warning.
 *
 * One entry is made each time the severity rises. It starts over after the glove ends the warning.
 * Cold has a single level and makes one entry per warning.
 * Entries are made when a thermal image arrives, so each one has its picture.
 */
class AlertTracker {
    /** [temp] and [side] are those of the hottest spot, or of the coldest one for [Severity.COLD]. */
    class Found(val severity: Severity, val side: Side, val temp: Int, val heat: Heat)

    private var cautionOn = false
    private var warningOn = false
    private var reached: Severity? = null
    private var reported: Severity? = null
    private var eventTemp = Int.MIN_VALUE
    private var newCold: Int? = null

    private var lastSharp: Hazard? = null
    private var lastSharpAt = 0L

    /**
     * Whether a sharp-object warning makes a new entry. Recognition comes and goes while the same thing
     * stays in view, so the same kind counts again only after it was quiet for 10 seconds.
     */
    fun onSharp(alert: GloveProtocol.SharpAlert, nowMs: Long): Boolean {
        val again = lastSharpAt != 0L && alert.hazard == lastSharp && nowMs - lastSharpAt < SHARP_QUIET_MS
        lastSharp = alert.hazard
        lastSharpAt = nowMs
        return !again
    }

    fun onAlert(alert: GloveProtocol.TempAlert) {
        when (alert.level) {
            GloveProtocol.TempLevel.COLD -> {
                if (alert.on) newCold = alert.temp
                return
            }
            GloveProtocol.TempLevel.HOT -> cautionOn = alert.on
            GloveProtocol.TempLevel.VERY_HOT -> warningOn = alert.on
        }
        if (alert.on) {
            raise(if (alert.level == GloveProtocol.TempLevel.VERY_HOT) Severity.WARNING else Severity.CAUTION)
            eventTemp = alert.temp
        }
        endIfOver()
    }

    /** The new entries, usually none. [critical] is in °C x100. */
    fun onFrame(heat: Heat, critical: Int): List<Found> = listOfNotNull(hot(heat, critical), cold(heat))

    private fun cold(heat: Heat): Found? {
        val temp = newCold ?: return null
        newCold = null
        return Found(Severity.COLD, Side.of(heat.coldSide), minOf(temp, heat.cold), heat)
    }

    private fun hot(heat: Heat, critical: Int): Found? {
        if (warningOn && heat.peak >= critical) raise(Severity.CRITICAL)
        val severity = reached
        var found: Found? = null
        if (severity != null && reported.let { it == null || severity > it }) {
            found = Found(severity, Side.of(heat.hotSide), maxOf(eventTemp, heat.peak), heat)
            reported = severity
            eventTemp = Int.MIN_VALUE
        }
        endIfOver()
        return found
    }

    private fun reset() {
        cautionOn = false
        warningOn = false
        reached = null
        reported = null
        eventTemp = Int.MIN_VALUE
    }

    /** The link closed: forget everything. */
    fun clear() {
        reset()
        newCold = null
    }

    private fun raise(to: Severity) {
        if (reached.let { it == null || to > it }) reached = to
    }

    private fun endIfOver() {
        if (!cautionOn && !warningOn && reached == reported) reset()
    }

    private companion object {
        const val SHARP_QUIET_MS = 10_000L
    }
}
