package edu.saihs.touchsense.ui.nav

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigationevent.NavigationEvent

/*
 * Page motion as in Google's own apps (Material "shared axis X"):
 *  - forward: the new page slides in a little from the end while fading in; the old one
 *    slides a little toward the start and fades out first.
 *  - back: the same, mirrored.
 *  - predictive back: while the user drags, the current page shrinks toward the swipe edge
 *    with rounded corners and the previous page slides back in underneath.
 */

private val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private const val AXIS_MS = 450
private const val FADE_OUT_MS = 150
private const val SHIFT = 0.1f   // of the page width

private fun <T : Any> sharedAxisX(forward: Boolean): AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform = {
    val dir = if (forward) 1 else -1
    ContentTransform(
        targetContentEnter = slideInHorizontally(tween(AXIS_MS, easing = Emphasized)) { (it * SHIFT * dir).toInt() } +
            fadeIn(tween(AXIS_MS - FADE_OUT_MS, delayMillis = FADE_OUT_MS, easing = LinearEasing)),
        initialContentExit = slideOutHorizontally(tween(AXIS_MS, easing = Emphasized)) { (-it * SHIFT * dir).toInt() } +
            fadeOut(tween(FADE_OUT_MS, easing = LinearEasing)),
    )
}

fun <T : Any> pushTransition() = sharedAxisX<T>(forward = true)

fun <T : Any> popTransition() = sharedAxisX<T>(forward = false)

/** Driven by the back gesture's progress, so specs are linear in time. */
fun <T : Any> predictivePopTransition(): AnimatedContentTransitionScope<Scene<T>>.(Int) -> ContentTransform = { edge ->
    // Swiping from the left edge pushes the page toward the right, and vice versa.
    val origin = if (edge == NavigationEvent.EDGE_RIGHT) TransformOrigin(0f, 0.5f) else TransformOrigin(1f, 0.5f)
    ContentTransform(
        targetContentEnter = slideInHorizontally(tween(AXIS_MS, easing = LinearEasing)) { -(it * SHIFT).toInt() } +
            fadeIn(tween(AXIS_MS, easing = LinearEasing), initialAlpha = 0.4f),
        initialContentExit = scaleOut(tween(AXIS_MS, easing = LinearEasing), targetScale = 0.9f, transformOrigin = origin) +
            fadeOut(tween(AXIS_MS, delayMillis = AXIS_MS / 2, easing = LinearEasing)),
        targetContentZIndex = -1f,   // the page being dismissed stays on top
    )
}

/**
 * Opaque page background for every destination, so pages don't show through each other
 * mid-transition. Corners round off as the page is dismissed (predictive back).
 */
@Composable
fun Page(content: @Composable () -> Unit) {
    val transition = LocalNavAnimatedContentScope.current.transition
    val corner by transition.animateDp(label = "pageCorner") { if (it == EnterExitState.PostExit) 28.dp else 0.dp }
    Box(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(corner))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) { content() }
}
