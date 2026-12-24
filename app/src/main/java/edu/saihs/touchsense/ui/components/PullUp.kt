package edu.saihs.touchsense.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlinx.coroutines.delay

/**
 * Pulling a page up past its end opens the next one: far enough, or with a flick. It works only while [ready], and only for a
 * swipe that starts at the end, so that scrolling down never runs on into another page.
 */
@Stable
class PullUp(
    val scroll: ScrollState,
    private val trigger: Float,
    private val flick: Float,
    private val ready: () -> Boolean,
    private val atEnd: () -> Boolean,
    private val onOpen: () -> Unit,
) : NestedScrollConnection {
    private var pulled by mutableFloatStateOf(0f)
    private var newSwipe = true
    private var counts = false
    private var settling = false

    /** From 0 to 1, where letting go opens the page. */
    val progress get() = (pulled / trigger).coerceAtMost(1f)
    val armed by derivedStateOf { pulled >= trigger }

    /** How far the page has come up with the finger, in pixels. */
    val lift get() = pulled * 0.6f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (newSwipe) {
            newSwipe = false
            counts = ready() && atEnd()
        }
        // The way back down first takes back what was pulled.
        if (pulled == 0f || available.y <= 0) return Offset.Zero
        settling = false
        val used = min(pulled, available.y)
        pulled -= used
        return Offset(0f, used)
    }

    /** What the page could not scroll any more. */
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || !counts || available.y >= 0) return Offset.Zero
        settling = false
        pulled = min(pulled - available.y, trigger * 1.5f)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        newSwipe = true
        if (pulled == 0f) return Velocity.Zero
        if (armed || pulled >= trigger / 4 && available.y < -flick) {
            onOpen()
            delay(500)   // the other page covers this one by then
            pulled = 0f
        } else {
            settling = true
            animate(pulled, 0f) { value, _ -> if (settling) pulled = value }
        }
        return available
    }
}

/** For the [CardPage] it is given to. */
@Composable
fun rememberPullUp(ready: Boolean, onOpen: () -> Unit): PullUp {
    val scroll = rememberScrollState()
    val isReady by rememberUpdatedState(ready)
    val open by rememberUpdatedState(onOpen)
    val density = LocalDensity.current
    val pull = remember(density, scroll) {
        with(density) {
            // A page that has just grown may not have scrolled all the way yet.
            val near = 40.dp.toPx()
            PullUp(scroll, 96.dp.toPx(), 600.dp.toPx(), { isReady }, { scroll.maxValue - scroll.value <= near }) { open() }
        }
    }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(pull.armed) { if (pull.armed) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    return pull
}
