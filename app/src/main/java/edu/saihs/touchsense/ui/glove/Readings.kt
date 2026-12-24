package edu.saihs.touchsense.ui.glove

import androidx.annotation.StringRes
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.Feel
import edu.saihs.touchsense.model.Felt
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.feltOf
import edu.saihs.touchsense.ui.components.Number
import edu.saihs.touchsense.ui.components.TwoNumbers
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.ToneColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The motors pause between two warnings; the colors must not blink with them. */
private const val HOLD_MS = 900L

/** The colors of what the glove is warning about now, null while it isn't. */
@Composable
fun rememberWarning(g: GloveState, h: Headline): ToneColors? {
    val now = g.connected && g.status?.vibrating == true
    var held by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf(Severity.CAUTION) }
    LaunchedEffect(now) { if (now) held = true else if (held) { delay(HOLD_MS); held = false } }
    LaunchedEffect(now, h.severity) { if (now && h.severity != null) last = h.severity }
    return if (now || held) AppTheme.extended.severity(h.severity ?: last) else null
}

/**
 * The two things a hand wants to know: how hot, and how far. [warning]: the card has the color of a danger, so the
 * numbers need none of their own. [explain]: also how it comes to the word below the first number.
 */
@Composable
fun Readings(g: GloveState, h: Headline, warning: ToneColors?, modifier: Modifier = Modifier, explain: Boolean = false) =
    TwoNumbers(modifier) {
        val s = g.status
        val ink = if (warning == null && h.severity != null) AppTheme.extended.severity(h.severity).text else LocalContentColor.current
        val waiting = stringResource(
            when { !g.connected -> R.string.link_returning; g.problem == LinkProblem.NO_SENSOR_BOARD -> R.string.no_readings; else -> R.string.first_reading },
        )
        val (word, why) = if (s == null) waiting to null else meaning(h, s, g)
        Number(
            if (h.severity == Severity.SHARP && h.sharp != null) stringResource(h.sharp) else h.tempC?.let { "${it.roundToInt()}°" },
            null, if (explain && why != null) stringResource(R.string.word_and_why, word, why) else word, ink,
        )
        Number(
            g.nearestCm?.takeIf { s?.distanceOk == true }?.toString(), stringResource(R.string.unit_cm), if (s == null) "" else stringResource(whereNearest(g)),
        )
    }

/** Where the nearest object is, or why there is no distance. */
@StringRes
fun whereNearest(g: GloveState): Int = when {
    g.status?.distanceOk == false -> R.string.no_distance
    g.distanceLate -> R.string.distance_late
    g.nearestCm == null -> R.string.nothing_within
    else -> g.direction.labelRes
}

/** What the large text means, in one word, and how it comes to that. */
@Composable
private fun meaning(h: Headline, s: DeviceStatus, g: GloveState): Pair<String, String?> {
    if (h.severity == Severity.SHARP && h.sharp != null) {
        val sharp = stringResource(Severity.SHARP.labelRes)
        // A dangerous temperature must not get lost behind the name.
        if (h.level != null && h.tempC != null) return stringResource(R.string.word_and_why, sharp, stringResource(h.level.labelRes).lowercase() + " ${h.tempC.roundToInt()}°") to null
        return sharp to h.tempC?.let { "${it.roundToInt()}°" }
    }
    if (h.tempC == null) return stringResource(R.string.no_temperature) to null
    val word = stringResource(h.level?.labelRes ?: R.string.level_calm)
    val limit = when (h.level) { Severity.CRITICAL -> s.criticalC; Severity.WARNING -> s.warningC; Severity.COLD -> s.coldC; else -> s.triggerC }.roundToInt()
    return when {
        h.sharp != null -> stringResource(R.string.word_and_why, word, stringResource(R.string.beside_hot, stringResource(h.sharp).lowercase())) to null
        h.level != null && g.on(GloveFunction.TEMPERATURE) == false -> stringResource(R.string.word_and_why, word, stringResource(R.string.no_warning)) to null
        h.level == null -> word to stringResource(R.string.until_warm, max(1, limit - h.tempC.roundToInt()))
        else -> word to stringResource(if (h.level == Severity.COLD) R.string.under_limit else R.string.over_limit, limit)
    }
}

// ---------------------------------------------------------------- What the hand feels

/** What the glove does with its motors now; null as long as nobody knows. */
fun feltNow(g: GloveState, h: Headline): Felt? = g.status?.let { s ->
    val warm = when { abs(s.peakLeftC - s.peakRightC) < 2 -> Direction.AHEAD; s.peakLeftC > s.peakRightC -> Direction.LEFT; else -> Direction.RIGHT }
    feltOf(s.pattern, h.severity, g.direction, g.nearestCm, s.nearCm, warm, distanceOnly = s.thermalOff)
        .let { f -> f.copy(buzz = f.buzz.map { it.copy(motors = Motor.running(it.motors, s.motors)) }) }
}

/** What the vibration is, and what it means. [motors]: how many are switched on. */
@Composable
fun told(f: Felt, g: GloveState, motors: Int): Pair<String, String?> {
    val four = Motor.isFour(g.status?.motors ?: 0)
    @Composable fun say(word: Int, why: Int?) = stringResource(word) to why?.let { stringResource(it) }
    val side = when (g.direction) { Direction.LEFT -> R.string.feel_left; Direction.AHEAD -> if (four) R.string.feel_front else R.string.feel_middle; Direction.RIGHT -> R.string.feel_right }
    return when (f.feel) {
        Feel.STILL -> say(R.string.feel_still, when {
            g.functions?.isEmpty() == true -> R.string.feel_still_off
            g.on(GloveFunction.GRASP) == true -> R.string.feel_still_grasp
            else -> R.string.feel_still_watch
        })
        Feel.GUIDE -> say(side, R.string.feel_closer)
        Feel.GUIDE_UNKNOWN -> say(side, R.string.feel_unknown)
        Feel.WARMTH -> say(if (four) R.string.feel_warmth_four else R.string.feel_warmth, R.string.feel_warmth_why)
        Feel.DANGER -> (if (motors == 6) stringResource(R.string.feel_all) else stringResource(R.string.feel_some, motors)) to stringResource(codeOf(f.danger))
        Feel.TOO_CLOSE -> say(if (four) R.string.feel_wrist_four else R.string.feel_wrist, R.string.feel_too_close)
        Feel.CLEARED -> say(R.string.feel_cleared, if (four) R.string.feel_cleared_why_four else R.string.feel_cleared_why)
        Feel.SWITCHED -> say(R.string.feel_switched, R.string.feel_switched_why)
        Feel.NO_RECOGNITION -> say(R.string.feel_no_recognition, if (four) R.string.feel_no_recognition_why_four else R.string.feel_no_recognition_why)
        Feel.BATTERY -> say(R.string.feel_battery, if (four) R.string.feel_battery_why_four else R.string.feel_battery_why)
        Feel.SHUTDOWN -> say(R.string.feel_shutdown, if (four) R.string.feel_shutdown_why_four else R.string.feel_shutdown_why)
        Feel.FAULT -> say(R.string.feel_fault, if (four) R.string.feel_fault_why_four else R.string.feel_fault_why)
        Feel.TEST -> say(R.string.feel_test, null)
    }
}

/** The rhythm of a warning in words. */
fun codeOf(s: Severity?): Int = when (s) {
    Severity.SHARP -> R.string.code_sharp
    Severity.CAUTION -> R.string.code_caution
    Severity.WARNING, Severity.CRITICAL -> R.string.code_warning
    Severity.COLD -> R.string.code_cold
    null -> R.string.code_any
}
