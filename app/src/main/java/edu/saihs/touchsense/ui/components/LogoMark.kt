package edu.saihs.touchsense.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.util.lerp
import edu.saihs.touchsense.link.ConnectionState
import kotlin.random.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The logo's hand with the eye in its palm, which shows the [link] to the glove: the eye sleeps while there is none, looks
 * around while the phone searches, and opens and lights up once both are connected. Then it blinks now and then.
 */
@Composable
fun LogoMark(link: ConnectionState, modifier: Modifier = Modifier) {
    // 0: closed, 1: open.
    val lid = remember { Animatable(if (link == ConnectionState.Disconnected) 0f else 1f) }
    // -1: to the left, 1: to the right.
    val gaze = remember { Animatable(0f) }
    // 0: a ring as in the logo, 1: a bright eye.
    val light = remember { Animatable(if (link == ConnectionState.Connected) 1f else 0f) }
    LaunchedEffect(link) {
        // Who has switched animations off gets the three states only.
        val still = currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f
        when (link) {
            ConnectionState.Connected -> {
                launch { gaze.animateTo(0f, tween(200)) }
                if (light.value < 1f) {
                    launch { light.animateTo(1f, spring(0.45f, Spring.StiffnessLow)) }
                    lid.animateTo(1f, spring(0.6f, Spring.StiffnessMediumLow))
                    delay(350)
                    if (!still) lid.blink()
                }
                while (!still) {
                    delay(Random.nextLong(5_000, 9_000))
                    lid.blink()
                }
            }
            ConnectionState.Connecting -> {
                launch { light.animateTo(0f, tween(250)) }
                lid.animateTo(1f, tween(250))
                while (!still) for (side in listOf(-1f, 1f)) {
                    gaze.animateTo(side, tween(420))
                    delay(420)
                }
            }
            else -> {
                launch { light.animateTo(0f, tween(250)) }
                launch { gaze.animateTo(0f, tween(250)) }
                lid.animateTo(0f, tween(380))
            }
        }
    }

    val ink = LocalContentColor.current
    val lit = MaterialTheme.colorScheme.primary
    Spacer(
        modifier.aspectRatio(WIDTH / HEIGHT).drawWithCache {
            val lines = PathParser().parsePathString(LOGO_HAND + LOGO_LID).toPath()
            val upperLid = Path()
            val below = Path()
            val iris = Path().apply { fillType = PathFillType.EvenOdd }
            onDrawBehind {
                scale(size.width / WIDTH, Offset.Zero) {
                    translate(-LEFT, -TOP) {
                        // The lid's curve bulges up when open and hangs down when closed; a cubic reaches 3/4 of its handles' height.
                        val handles = LID - lerp(-57f, 67.3f, lid.value) * 4 / 3
                        for (p in listOf(upperLid, below)) {
                            p.rewind()
                            p.moveTo(RIGHT_END, LID)
                            p.cubicTo(243.75f, handles, 109.25f, handles, LEFT_END, LID)
                        }
                        below.lineTo(LEFT_END, 440f)
                        below.lineTo(RIGHT_END, 440f)
                        below.close()

                        val glow = light.value
                        val eye = EYE + Offset(30 * gaze.value, 0f)
                        iris.reset()   // rewind() would forget how it is filled
                        iris.addOval(Rect(eye, 60 + 14 * (glow - 1).coerceAtLeast(0f)))
                        if (glow < 1) iris.addOval(Rect(eye, 32 * (1 - glow)))
                        if (glow > 0.5f) iris.addOval(Rect(eye + Offset(18f, -19f), 30 * (glow.coerceAtMost(1f) - 0.5f)))
                        clipPath(below) { drawPath(iris, lerp(ink, lit, glow.coerceIn(0f, 1f)), alpha = (lid.value * 5).coerceIn(0f, 1f)) }

                        drawPath(upperLid, ink, style = LOGO_PEN)
                        drawPath(lines, ink, style = LOGO_PEN)
                    }
                }
            }
        },
    )
}

private suspend fun Animatable<Float, AnimationVector1D>.blink() {
    animateTo(0.04f, tween(90))
    animateTo(1f, tween(170))
}

/*
 * The lines of res/drawable/logo_mark.xml, which Logo/build_logo.py makes. The upper lid and the eye are left out here:
 * they move.
 */
private const val WIDTH = 390f
private const val HEIGHT = 419f
private const val LEFT = 27f
private const val TOP = 23f
private val LOGO_PEN = Stroke(28f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val EYE = Offset(176.5f, 277f)

/** The height at which the upper lid begins and ends. */
private const val LID = 263.3f
private const val LEFT_END = 42f
private const val RIGHT_END = 311f

internal const val LOGO_HAND = "M42.0,263.3V155.6A33.6,33.6 0 0 1 109.2,155.6V97.6A33.6,33.6 0 0 1 176.5,97.6V71.6A33.6,33.6 0 0 1 243.8,71.6V107.6A33.6,33.6 0 0 1 311.0,107.6V263.3" +
    "M109.2,155.6V166.6M176.5,97.6V152.6M243.8,107.6V166.6"
internal const val LOGO_LID = "M191.99,427.00C270.22,426.96 323.98,364.03 360.28,301.84C365.12,293.55 369.76,285.14 374.16,276.61C378.31,268.55 382.22,260.35 386.76,252.50" +
    "C389.29,248.12 392.03,243.85 394.97,239.72C395.90,238.42 396.85,237.13 397.82,235.86C398.62,234.80 399.50,233.78 400.18,232.63C401.00,231.25 401.55,229.73 401.82,228.15" +
    "C403.08,220.65 397.56,213.61 389.98,213.04C387.31,212.84 384.61,213.48 382.31,214.85C380.94,215.68 379.77,216.79 378.58,217.86C376.79,219.46 375.04,221.10 373.31,222.76" +
    "C356.94,238.51 341.56,257.28 328.09,275.57C324.30,280.72 320.60,285.95 317.00,291.24C314.46,295.00 312.04,298.83 309.45,302.56C305.34,308.47 300.83,314.10 295.97,319.41" +
    "C283.17,333.38 267.93,345.06 251.12,353.79C189.50,385.80 114.28,374.82 64.22,326.78C63.07,325.67 61.93,324.54 60.81,323.40C59.68,322.25 58.16,320.28 56.79,319.53" +
    "C55.62,318.87 54.21,318.72 52.92,319.11C50.82,319.74 49.37,321.72 49.37,323.90C49.36,325.64 50.60,329.12 51.19,330.85C56.06,345.05 65.64,358.84 75.47,370.08" +
    "C104.51,403.30 147.18,427.02 191.99,427.00Z"
