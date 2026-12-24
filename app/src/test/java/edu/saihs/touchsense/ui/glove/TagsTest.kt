package edu.saihs.touchsense.ui.glove

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {
    private val area = Size(400f, 300f)
    private val buttons = listOf(Rect(296f, 0f, 400f, 50f), Rect(338f, 238f, 400f, 300f))
    private fun place(vararg tags: Tag) = placeTags(tags.toList(), area, 6f, buttons)
    private fun Tag.at(o: Offset) = Rect(o, Size(width, height))

    @Test
    fun standsAboveTheThing() {
        assertEquals(Offset(100f, 100f - 6 - 28), place(Tag(90f, 28f, Rect(100f, 100f, 250f, 200f))).single())
    }

    @Test
    fun goesBelowWhenThereIsNoRoomAbove() {
        assertEquals(Offset(100f, 126f), place(Tag(90f, 28f, Rect(100f, 10f, 250f, 120f))).single())
    }

    @Test
    fun goesOnTheThingThatFillsThePicture() {
        assertEquals(Offset(16f, 16f), place(Tag(90f, 28f, Rect(10f, 10f, 390f, 290f))).single())
    }

    @Test
    fun staysOffTheButtonsAndInsideThePicture() {
        // Above this one is the pill at the top right, and its label is wider than what is left of the picture.
        val tag = Tag(90f, 28f, Rect(330f, 60f, 396f, 150f))
        val at = tag.at(place(tag).single()!!)
        assertTrue("$at", at.left >= 0 && at.right <= area.width && at.top >= 0 && at.bottom <= area.height)
        assertTrue("$at", buttons.none { it.overlaps(at) })
    }

    @Test
    fun leavesOutALabelWithoutRoomButNeverTheFirst() {
        val here = Rect(100f, 100f, 200f, 130f)
        val all = List(9) { Tag(180f, 28f, here) }
        val spots = place(*all.toTypedArray())
        assertNotNull(spots.first())
        assertNull(spots.last())
        val shown = spots.mapIndexedNotNull { i, o -> o?.let { all[i].at(it) } }
        for (a in shown.indices) for (b in a + 1 until shown.size) assertFalse("${shown[a]} ${shown[b]}", shown[a].overlaps(shown[b]))
    }

    @Test
    fun showsTheFirstEvenWhereEverythingIsTaken() {
        val spot = placeTags(listOf(Tag(90f, 28f, Rect(100f, 100f, 200f, 200f))), area, 6f, listOf(Rect(0f, 0f, 400f, 300f))).single()!!
        assertTrue("$spot", spot.x in 0f..310f && spot.y in 0f..272f)
    }
}
