package edu.saihs.touchsense.ui.glove

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/** A label looking for its place on the picture: its size in pixels, and the thing [of] it names. */
class Tag(val width: Float, val height: Float, val of: Rect)

/**
 * Places each label next to the thing it names, the most important first: inside [area], and neither on [taken]
 * (the buttons on the picture) nor on a label placed before. Null means there is no room, so it is left out; only the
 * first one is always shown.
 */
fun placeTags(tags: List<Tag>, area: Size, gap: Float, taken: List<Rect>): List<Offset?> {
    val used = taken.toMutableList()
    return tags.mapIndexed { i, tag ->
        val lowest = area.height - tag.height
        val places = spots(tag, gap).map { Rect(Offset(it.x.coerceIn(0f, maxOf(0f, area.width - tag.width)), it.y.coerceIn(0f, maxOf(0f, lowest))) , Size(tag.width, tag.height)) to (it.y in 0f..lowest) }
        val free = places.firstOrNull { (place, fits) -> fits && used.none { it.overlaps(place) } }?.first
        val place = free ?: if (i == 0) places.minBy { (place, _) -> used.sumOf { covered(it, place).toDouble() } }.first else return@mapIndexed null
        used += place
        place.topLeft
    }
}

/** Above the thing, below it, then on it; at its left side first. */
private fun spots(t: Tag, gap: Float): List<Offset> {
    val right = t.of.right - t.width
    val rows = listOf(t.of.top - gap - t.height, t.of.bottom + gap, t.of.top + gap, t.of.bottom - gap - t.height)
    return rows.flatMapIndexed { i, y ->
        val inset = if (i < 2) 0f else gap
        listOf(Offset(t.of.left + inset, y), Offset(right - inset, y))
    }
}

private fun covered(a: Rect, b: Rect) = a.intersect(b).let { if (it.width > 0 && it.height > 0) it.width * it.height else 0f }
