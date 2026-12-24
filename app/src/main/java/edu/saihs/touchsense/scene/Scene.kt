package edu.saihs.touchsense.scene

import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Thing
import edu.saihs.touchsense.vision.Box

/*
 * What is marked on one picture of the glove's camera, all three functions together. No Android classes here,
 * so the unit tests cover it. Positions are 0-1 of the picture without lens distortion.
 *
 * The rules, so that three functions on one picture stay readable:
 * - One object, one frame. A frame alone means "this is what the hand is reaching for"; color always means danger.
 * - Temperature gets no frame: the hot part itself is tinted and outlined, along the edges the camera sees.
 * - What belongs to the object the hand is reaching for goes on that object's label.
 */

/** Everything marked on one picture. */
class Scene(
    /** What the hand is reaching for; null when nothing is near, or grasp assistance is off. */
    val target: Target?,
    /** Places at the glove's temperature levels, the most dangerous first. Empty when temperature alerts are off. */
    val heat: List<HeatMark>,
    /** Sharp objects other than [target], the surest first. Empty when the recognition of sharp objects is off. */
    val sharp: List<SharpMark>,
    /** A dangerous temperature beyond the edge of the picture: the thermal camera sees more than the camera. */
    val outside: Outside?,
) {
    /** A sharp object is marked, as [target] or on its own. */
    val hazard: Hazard? get() = target?.hazard ?: sharp.firstOrNull()?.hazard

    companion object {
        val EMPTY = Scene(null, emptyList(), emptyList(), null)
    }
}

/** The object the hand is reaching for. */
data class Target(
    /** Null: something is there, but the recognition has no name for it. */
    val thing: Thing?,
    val box: Box,
    /** Null when the distance sensor does not reach it. */
    val distanceMm: Int?,
    /** It is the nearest object, the one the glove's vibration points to. */
    val nearest: Boolean,
    /** Its temperature is dangerous: one of [Scene.heat]. */
    val heat: HeatMark? = null,
    /** It is sharp. */
    val hazard: Hazard? = null,
)

/** One place that is too hot or too cold. */
class HeatMark(
    val severity: Severity,
    /** Its hottest (or coldest) point in °C. */
    val peakC: Float,
    val box: Box,
    /** Its outline as separate short lines: x0, y0, x1, y1 of each. Empty when only its direction is known. */
    val outline: FloatArray,
)

class SharpMark(val hazard: Hazard, val thing: Thing?, val box: Box)

/** A dangerous temperature outside the picture; [x] and [y] are the point on the picture's edge towards it. */
class Outside(val severity: Severity, val peakC: Float, val x: Float, val y: Float)
