package edu.saihs.touchsense.ui.glove

import androidx.annotation.StringRes
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.SharpState

/** The parts of the glove that its drawing names. */
enum class Part(@param:StringRes val label: Int, @param:StringRes val fullName: Int = label) {
    BATTERY(R.string.part_battery), MOTORS(R.string.part_motors), DISPLAY(R.string.part_display),
    THERMAL(R.string.part_thermal, R.string.thermal_camera), DISTANCE(R.string.part_distance, R.string.distance_sensor), CAMERA(R.string.part_camera), BOARD(R.string.part_board),
}

/**
 * Something that does not work: what it is, and what that means for the hand and what helps. [part]: where on the glove.
 * [broken]: false when nothing needs repair, as when the glove switched it off itself to save the battery.
 */
enum class Fault(val part: Part?, @param:StringRes val title: Int, @param:StringRes val text: Int, val broken: Boolean = true) {
    INCOMPATIBLE(Part.BOARD, R.string.fault_incompatible, R.string.problem_incompatible),
    NO_SENSOR_BOARD(Part.BOARD, R.string.fault_board, R.string.fault_board_text),
    /** Somebody tests it with a computer; its sensors may be stopped. */
    TESTING(null, R.string.fault_testing, R.string.fault_testing_text, broken = false),
    NO_THERMAL(Part.THERMAL, R.string.fault_thermal, R.string.fault_thermal_text),
    NO_DISTANCE(Part.DISTANCE, R.string.fault_distance, R.string.fault_distance_text),
    CAMERA_OFF(Part.CAMERA, R.string.fault_camera_off, R.string.fault_camera_off_text, broken = false),
    NO_CAMERA(Part.CAMERA, R.string.fault_camera, R.string.fault_camera_text),
    NO_PICTURE(Part.CAMERA, R.string.fault_picture, R.string.fault_camera_text),
    TOO_DARK(Part.CAMERA, R.string.fault_dark, R.string.fault_dark_text, broken = false),
    TOO_SLOW(null, R.string.fault_slow, R.string.fault_slow_text, broken = false),
    NO_RECOGNITION(null, R.string.fault_recognition, R.string.fault_recognition_text),
    /** Between glove and phone. */
    WEAK_SIGNAL(null, R.string.fault_signal, R.string.fault_signal_text, broken = false),
    NO_FUEL_GAUGE(Part.BATTERY, R.string.fault_gauge, R.string.fault_harmless),
    NO_DISPLAY(Part.DISPLAY, R.string.fault_display, R.string.fault_harmless),
}

/** With one of these nobody knows how the other parts are: what they read is missing or old. */
private val HIDES_THE_REST = setOf(Fault.INCOMPATIBLE, Fault.NO_SENSOR_BOARD, Fault.TESTING)

/** Why [part] is not fine, or why nobody can tell; null when it is. */
fun List<Fault>.at(part: Part): Fault? = firstOrNull { it.part == part || it in HIDES_THE_REST }

/** Whether the model has the part. */
val Fault.onModel: Boolean get() = part?.pieces?.isNotEmpty() == true

/** The one that takes the place of "All parts are fine": one that hides the rest, else best one that the model can point at. */
fun List<Fault>.forTitle(): Fault? = firstOrNull { it in HIDES_THE_REST }
    ?: filter { it.onModel }.let { all -> all.firstOrNull { it.broken } ?: all.firstOrNull() }
    ?: firstOrNull { it.broken && it.part != null }

/**
 * What does not work, the most important first; empty also as long as the glove has not told. With [video], the picture
 * a screen shows, only what the hand would miss there; without it every part counts.
 */
fun faultsOf(g: GloveState, video: GloveVideo<*>? = null): List<Fault> {
    if (!g.connected) return emptyList()
    // Everything else that is missing then is only a consequence.
    when (g.problem) {
        LinkProblem.INCOMPATIBLE -> return listOf(Fault.INCOMPATIBLE)
        LinkProblem.NO_SENSOR_BOARD -> return listOf(Fault.NO_SENSOR_BOARD)
        LinkProblem.TESTING -> return listOf(Fault.TESTING)
        else -> Unit
    }
    val s = g.status
    val sharp = g.on(GloveFunction.SHARP) == true
    return buildList {
        if (s?.sensorOk == false || g.problem == LinkProblem.NO_THERMAL) add(Fault.NO_THERMAL)
        if (s?.distanceOk == false) add(Fault.NO_DISTANCE)
        val missed = video == null || sharp || video != GloveVideo.Hidden
        when {
            s?.cameraOff == true -> if (missed) add(Fault.CAMERA_OFF)
            s?.cameraOk == false -> if (missed) add(Fault.NO_CAMERA)
            video == GloveVideo.Lost || sharp && g.sharpProblem == SharpState.NO_VIDEO -> add(Fault.NO_PICTURE)
            !sharp -> Unit
            g.sharpProblem == SharpState.TOO_DARK -> add(Fault.TOO_DARK)
            g.sharpProblem == SharpState.LATE -> add(Fault.TOO_SLOW)
            g.sharpProblem == SharpState.BROKEN -> add(Fault.NO_RECOGNITION)
        }
        // A weak link is why pictures stay away or come late.
        if (g.weakSignal) { removeAll { it == Fault.NO_PICTURE || it == Fault.TOO_SLOW }; add(Fault.WEAK_SIGNAL) }
        if (video == null) {
            if (s?.fuelGaugeOk == false) add(Fault.NO_FUEL_GAUGE)
            if (s?.displayOk == false) add(Fault.NO_DISPLAY)
        }
    }
}
