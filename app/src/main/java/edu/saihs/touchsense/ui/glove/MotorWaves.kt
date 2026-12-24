package edu.saihs.touchsense.ui.glove

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.components.WHOLE
import edu.saihs.touchsense.ui.components.rememberBeat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The motors that run at this moment. */
@Composable
fun motorsNow(g: GloveState): Set<Motor> {
    val buzz = feltNow(g)?.buzz.orEmpty()
    val beat = rememberBeat(buzz)
    val mask = (if (beat == WHOLE) buzz else listOfNotNull(buzz.getOrNull(beat))).fold(0) { m, b -> m or b.motors }
    return Motor.entries.filterTo(HashSet()) { mask and it.mask != 0 }
}

/**
 * Waves around the motors that are [running]: rings that lie on the hand and grow. They go over a picture of the [model]
 * seen through [camera], whose motors have gone [open] (0-1) of their way. Nothing is drawn while no motor runs.
 */
@Composable
fun MotorWaves(model: GloveModel, running: Set<Motor>, camera: (Size) -> ModelCamera, open: () -> Float, modifier: Modifier) {
    // A buzz can be as short as 150 ms; its waves fade out after it.
    val strength = Motor.entries.map { m -> animateFloatAsState(if (m in running) 1f else 0f, tween(if (m in running) 60 else 400)) }
    val moving by remember { derivedStateOf { strength.any { it.value > 0f } } }
    if (!moving) return
    val color = MaterialTheme.colorScheme.primary
    val time by rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(WAVES * WAVE_MS, easing = LinearEasing)))
    Canvas(modifier) {
        val view = camera(size)
        val pen = Stroke(2.4.dp.toPx())
        Motor.entries.forEachIndexed { i, motor ->
            val clear = strength[i].value
            if (clear == 0f) return@forEachIndexed
            val holder = model.pieces.first { it.id == motor.pieces.last() }
            val middle = holder.middle + holder.move * open()
            repeat(WAVES) { w ->
                val t = (time + w.toFloat() / WAVES) % 1f
                drawPath(view.ring(middle, HOLDER_MM + t * REACH_MM), color, alpha = clear * (1 - t), style = pen)
            }
        }
    }
}

/** A level circle of [radius] mm around [middle]. */
private fun ModelCamera.ring(middle: P3, radius: Float) = Path().apply {
    for (i in 0 until CORNERS) {
        val a = 2 * PI.toFloat() * i / CORNERS
        val p = place(middle + P3(radius * cos(a), radius * sin(a), 0f))
        if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}

private const val WAVES = 3
/** From one wave to the next. */
private const val WAVE_MS = 330
/** How large the holder of a motor is, and how far beyond it the waves go. */
private const val HOLDER_MM = 12.5f
private const val REACH_MM = 20f
private const val CORNERS = 48
