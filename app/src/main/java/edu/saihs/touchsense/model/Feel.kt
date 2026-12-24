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
    CLEARED, SWITCHED, NO_RECOGNITION, BATTERY, SHUTDOWN, FAULT, TEST,
}

/** What a hand in the glove feels now. [buzz] repeats; it is empty when nothing runs, or when the app can't know. */
data class Felt(val feel: Feel, val buzz: List<Buzz> = emptyList(), val danger: Severity? = null)

private val SIDES = Motor.LEFT.mask or Motor.RIGHT.mask
private const val SHORT = 150
private const val LONG = 500

private fun all(onMs: Int, offMs: Int) = Buzz(Motor.ALL, onMs, offMs)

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
    val motor = when (side) { Direction.LEFT -> Motor.LEFT; Direction.AHEAD -> Motor.FRONT; Direction.RIGHT -> Motor.RIGHT }
    return Buzz(motor.mask, 200, if (distanceCm <= nearCm) 150 else if (distanceCm <= 30) 300 else 600)
}

/**
 * [pattern]: the glove's number for what it plays (`pattern_id` in protocol/PROTOCOL.md 7.12). [danger]: the most important
 * one in view. [warmSide]: where the hottest spot is.
 */
fun feltOf(pattern: Int, danger: Severity?, side: Direction, distanceCm: Int?, nearCm: Int, warmSide: Direction): Felt = when (pattern) {
    0x00 -> Felt(Feel.STILL)
    0x01 -> Felt(Feel.GUIDE, listOf(guideBuzz(side, distanceCm ?: 80, nearCm)))
    // The glove plays this one only close to an object, so always at the fast pace.
    0x12 -> guideBuzz(side, 0, nearCm).let { Felt(Feel.GUIDE_UNKNOWN, listOf(it, it.copy(motors = Motor.BACK.mask))) }
    0x02 -> Felt(Feel.WARMTH, listOf(Buzz(when (warmSide) { Direction.LEFT -> Motor.LEFT; Direction.AHEAD -> Motor.BACK; Direction.RIGHT -> Motor.RIGHT }.mask, 1000, 0)))
    0x10 -> Felt(Feel.SWITCHED, listOf(Buzz(Motor.BACK.mask, SHORT, 350)))
    0x11 -> Felt(Feel.NO_RECOGNITION, listOf(Buzz(Motor.LEFT.mask, SHORT, 100), Buzz(Motor.BACK.mask, SHORT, 100), Buzz(Motor.RIGHT.mask, SHORT, 300)))
    // One short pulse for each stage below 20 %; at the second one the link is gone already.
    0x13 -> Felt(Feel.BATTERY, listOf(Buzz(SIDES, LONG, 250), Buzz(SIDES, SHORT, 300)))
    0x14 -> Felt(Feel.SHUTDOWN, List(3) { Buzz(SIDES or Motor.BACK.mask, LONG, 250) })
    0x20 -> Felt(Feel.DANGER, danger?.let(::buzzOf) ?: listOf(all(LONG, LONG)), danger)
    0x21 -> Felt(Feel.CLEARED, listOf(Buzz(Motor.BACK.mask, LONG, 300)))
    0x30 -> Felt(Feel.FAULT, listOf(all(LONG, 500)))
    else -> Felt(if (pattern >= 0x80) Feel.TEST else Feel.STILL)
}
