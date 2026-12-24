package edu.saihs.touchsense.model

/** One step of a vibration: which [motors] run ([Motor.mask]) and for how long, and the pause after it. */
data class Buzz(val motors: Int, val onMs: Int, val offMs: Int)

/** Why the glove vibrates. */
enum class Feel {
    STILL,
    /** Points to the nearest object. */
    GUIDE,
    /** The same, but it is close and the recognition has not seen it. */
    GUIDE_UNKNOWN,
    WARMTH,
    /** All motors warn; [Felt.danger] says of what, if known. */
    DANGER,
    /** With a low battery, the only warning left: something is about to touch the hand. */
    TOO_CLOSE,
    CLEARED, SWITCHED, NO_RECOGNITION, BATTERY, SHUTDOWN, FAULT, TEST,
}

/** What a hand in the glove feels now. [buzz] repeats; it is empty when nothing runs, or when the app can't know. */
data class Felt(val feel: Feel, val buzz: List<Buzz> = emptyList(), val danger: Severity? = null)

private const val ALL = 0x3F
private const val WRIST = 0x07
private const val SHORT = 150
private const val LONG = 500

private fun all(onMs: Int, offMs: Int) = Buzz(ALL, onMs, offMs)

/*
 * Motors, lengths and pauses are those of firmware/sensor/src/core/vocab.cpp. Whoever changes them there has to change
 * them here: the app draws them so that a wearer learns to tell them apart.
 */

/** How the glove warns about [s]. It knows two heat levels; the critical one is the app's own and feels like a warning. */
fun buzzOf(s: Severity): List<Buzz> = when (s) {
    Severity.SHARP -> listOf(all(SHORT, SHORT), all(SHORT, SHORT), all(SHORT, SHORT), all(LONG, LONG))
    Severity.CAUTION -> listOf(all(LONG, 250), all(LONG, 1000))
    Severity.WARNING, Severity.CRITICAL -> listOf(all(LONG, 250), all(LONG, 400))
    Severity.COLD -> listOf(all(LONG, SHORT), all(SHORT, SHORT), all(SHORT, 1000))
}

/** One pulse at the side of the object. It comes the faster the closer the object is. */
fun guideBuzz(side: Direction, distanceCm: Int, nearCm: Int): Buzz {
    val motor = when (side) { Direction.LEFT -> Motor.FINGER_LEFT; Direction.AHEAD -> Motor.FINGER_MIDDLE; Direction.RIGHT -> Motor.FINGER_RIGHT }
    return Buzz(motor.mask, 200, if (distanceCm <= nearCm) 150 else if (distanceCm <= 30) 300 else 600)
}

/**
 * [pattern]: the glove's number for what it plays (`pattern_id` in docs/protocol.md). [danger]: the most important one in
 * view. [warmSide]: where the hottest spot is. [distanceOnly]: the battery is so low that the glove only measures distances.
 */
fun feltOf(pattern: Int, danger: Severity?, side: Direction, distanceCm: Int?, nearCm: Int, warmSide: Direction, distanceOnly: Boolean = false): Felt = when (pattern) {
    0x00 -> Felt(Feel.STILL)
    0x01 -> Felt(Feel.GUIDE, listOf(guideBuzz(side, distanceCm ?: 80, nearCm)))
    0x12 -> guideBuzz(side, distanceCm ?: 0, nearCm).let { Felt(Feel.GUIDE_UNKNOWN, listOf(it, it.copy(motors = Motor.WRIST_MIDDLE.mask))) }
    0x02 -> Felt(Feel.WARMTH, listOf(Buzz(when (warmSide) { Direction.LEFT -> Motor.WRIST_LEFT; Direction.AHEAD -> Motor.WRIST_MIDDLE; Direction.RIGHT -> Motor.WRIST_RIGHT }.mask, 1000, 0)))
    0x10 -> Felt(Feel.SWITCHED, listOf(Buzz(Motor.WRIST_MIDDLE.mask, SHORT, 350)))
    0x11 -> Felt(Feel.NO_RECOGNITION, listOf(Buzz(Motor.WRIST_LEFT.mask, SHORT, 100), Buzz(Motor.WRIST_MIDDLE.mask, SHORT, 100), Buzz(Motor.WRIST_RIGHT.mask, SHORT, 300)))
    0x13 -> Felt(Feel.BATTERY, listOf(Buzz(Motor.WRIST_LEFT.mask or Motor.WRIST_RIGHT.mask, LONG, 250)))
    0x14 -> Felt(Feel.SHUTDOWN, List(3) { Buzz(WRIST, LONG, 250) })
    0x20 -> if (distanceOnly) Felt(Feel.TOO_CLOSE, listOf(Buzz(WRIST, LONG, 1000))) else Felt(Feel.DANGER, danger?.let(::buzzOf) ?: listOf(all(LONG, LONG)), danger)
    0x21 -> Felt(Feel.CLEARED, listOf(Buzz(Motor.WRIST_MIDDLE.mask, LONG, 300)))
    0x30 -> Felt(Feel.FAULT, listOf(all(LONG, 500)))
    else -> Felt(if (pattern >= 0x80) Feel.TEST else Feel.STILL)
}
