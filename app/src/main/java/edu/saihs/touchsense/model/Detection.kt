package edu.saihs.touchsense.model

import kotlin.math.max
import kotlin.math.min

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
