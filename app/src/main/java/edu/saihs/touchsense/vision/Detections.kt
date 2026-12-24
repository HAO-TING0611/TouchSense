package edu.saihs.touchsense.vision

import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Thing
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// The same steps as tools/pc_vision/detect.py. No Android dependency, so the unit tests cover it.

/** Left, top, right and bottom, 0-1 of the picture. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    private val area get() = (right - left) * (bottom - top)

    /** How much two boxes cover each other: 0 = not at all, 1 = the same. */
    fun overlap(b: Box): Float {
        val w = min(right, b.right) - max(left, b.left)
        val h = min(bottom, b.bottom) - max(top, b.top)
        if (w <= 0 || h <= 0) return 0f
        return w * h / (area + b.area - w * h)
    }
}

/** A sharp object in the picture. */
data class Detection(val hazard: Hazard, val confidence: Float, val box: Box)

/** Anything recognised in the picture, for showing it; the glove only gets [Detection]s. */
data class Recognized(
    /** Null without a name of its own. */
    val thing: Thing?,
    /** Null when it is harmless. */
    val hazard: Hazard?,
    /** Part of a person. */
    val body: Boolean,
    val confidence: Float, val box: Box,
)

/** One line of sharp_classes.txt: the glove's number for the danger (0 = harmless) and the model's name for it. */
class Kind(line: String) {
    val hazard = Hazard.fromCode(line.substringBefore(' ').toInt())
    private val name = line.substringAfter(' ').trim()
    val thing = Thing.of(name)
    val body = name in Thing.BODY
}

/** Something the model knows, sharp or not; [kind] is the line number in sharp_classes.txt. */
data class Found(val kind: Int, val confidence: Float, val box: Box)

/** The model only knows things the right way up, but a hand turns, so it also looks at turned pictures. */
enum class Turn(private val x: (Float, Float) -> Float, private val y: (Float, Float) -> Float) {
    NONE({ x, _ -> x }, { _, y -> y }),
    RIGHT({ _, y -> y }, { x, _ -> 1 - x }),
    HALF({ x, _ -> 1 - x }, { _, y -> 1 - y }),
    LEFT({ _, y -> 1 - y }, { x, _ -> x });

    /** From the turned square back to the square as it was. */
    fun back(b: Box): Box {
        val ax = x(b.left, b.top); val ay = y(b.left, b.top)
        val bx = x(b.right, b.bottom); val by = y(b.right, b.bottom)
        return Box(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by))
    }

    /** Which pixel of the square ([size] x [size], row by row) shows at [column], [row] of the turned one. */
    fun source(column: Int, row: Int, size: Int): Int = when (this) {
        NONE -> row * size + column
        RIGHT -> (size - 1 - column) * size + row
        HALF -> (size - 1 - row) * size + size - 1 - column
        LEFT -> column * size + size - 1 - row
    }
}

/** Fixed low limit from the protocol. The limit for warnings is a setting of the glove. */
const val CONFIDENCE_FLOOR = 0.25f

/**
 * Reads the model's output: for each of [count] places a box (center and size in pixels) and one score per kind,
 * stored value by value: all x first, then all y, and so on.
 */
fun readOutput(out: FloatArray, count: Int, size: Int): List<Found> {
    val kinds = out.size / count - 4
    val found = mutableListOf<Found>()
    for (i in 0 until count) {
        var kind = 0
        for (k in 1 until kinds) if (out[(4 + k) * count + i] > out[(4 + kind) * count + i]) kind = k
        val confidence = out[(4 + kind) * count + i]
        if (confidence <= CONFIDENCE_FLOOR) continue
        val x = out[i] / size; val y = out[count + i] / size
        val w = out[2 * count + i] / size / 2; val h = out[3 * count + i] / size / 2
        found += Found(kind, confidence, Box(x - w, y - h, x + w, y + h))
    }
    return dropRepeats(found, 0.7f)
}

/** Keeps the surest of the boxes that cover each other by more than [limit], whatever kind they are. */
fun dropRepeats(found: List<Found>, limit: Float): List<Found> {
    val kept = mutableListOf<Found>()
    for (f in found.sortedByDescending { it.confidence }) if (kept.all { it.box.overlap(f.box) < limit }) kept += f
    return kept
}

/**
 * Joins what was seen in the turned pictures, surest first. Harmless kinds take part too:
 * a spoon that is surely a spoon must win over the same thing taken for a knife.
 */
fun sharpOnly(found: List<Found>, hazards: List<Hazard?>): List<Detection> =
    dropRepeats(found, 0.5f).mapNotNull { f -> hazards[f.kind]?.let { Detection(it, f.confidence, f.box) } }

/**
 * Whether the picture shows enough to judge. In the dark or behind a finger "nothing seen" does not mean "nothing there".
 * Two limits each, so it does not keep switching at the border. The numbers are provisional.
 */
class ViewCheck {
    private var ok = true

    /** [gray] is the brightness (0-255) of the picture made small, about 80x60. */
    fun clear(gray: FloatArray): Boolean {
        val light = gray.average()
        val contrast = sqrt(gray.sumOf { (it - light) * (it - light) } / gray.size)
        ok = if (ok) light > 20 && contrast > 6 else light > 28 && contrast > 10
        return ok
    }
}
