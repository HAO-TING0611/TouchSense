package edu.saihs.touchsense.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Buzz
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.theme.Round
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/** For [Rhythm] and [HandMap]: show the whole phrase, not one moment of it. */
const val WHOLE = -2
private const val PAUSE = -1

/** Which step of [buzz] runs now. It keeps the glove's lengths and pauses, but does not follow the glove itself. */
@Composable
fun rememberBeat(buzz: List<Buzz>): Int {
    var step by remember { mutableIntStateOf(PAUSE) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(buzz, lifecycle) {
        step = PAUSE
        if (buzz.isEmpty()) return@LaunchedEffect
        // With the phone's animations switched off, nothing blinks.
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) { step = WHOLE; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) buzz.forEachIndexed { i, b ->
                step = i
                delay(b.onMs.toLong())
                if (b.offMs > 0) { step = PAUSE; delay(b.offMs.toLong()) }
            }
        }
    }
    return step
}

/**
 * A vibration as it runs: a bar for each buzz and a gap for each pause, both to scale ([perSecond] wide for a second).
 * [rounds]: how many times the phrase is drawn, so that one can see how close the pulses follow each other.
 */
@Composable
fun Rhythm(buzz: List<Buzz>, modifier: Modifier = Modifier, height: Dp = 10.dp, perSecond: Dp = 30.dp, beat: Int = WHOLE, rounds: Int = 1, color: Color = LocalContentColor.current) {
    val ms = buzz.sumOf { it.onMs + it.offMs } * rounds - (buzz.lastOrNull()?.offMs ?: 0)
    Canvas(modifier.size(perSecond * (ms / 1000f), height)) {
        var x = 0f
        repeat(rounds) {
            buzz.forEachIndexed { i, b ->
                val w = b.onMs / 1000f * perSecond.toPx()
                drawRoundRect(if (beat == WHOLE || beat == i) color else color.copy(alpha = 0.42f), Offset(x, 0f), Size(w, size.height), CornerRadius(minOf(w, size.height) / 2))
                x += w + b.offMs / 1000f * perSecond.toPx()
            }
        }
    }
}

/** Where the motors sit on the back of a right hand, in the units of [HAND]. */
private val SPOTS = mapOf(
    Motor.FINGER_LEFT to Offset(25f, 33f), Motor.FINGER_MIDDLE to Offset(38f, 33f), Motor.FINGER_RIGHT to Offset(51f, 33f),
    Motor.WRIST_LEFT to Offset(25f, 47f), Motor.WRIST_MIDDLE to Offset(38f, 47f), Motor.WRIST_RIGHT to Offset(51f, 47f),
)

/** The same with four motors: front, left and right, and one towards the wrist. */
private val FOUR_SPOTS = mapOf(
    Motor.FINGER_MIDDLE to Offset(38f, 30.5f), Motor.FINGER_LEFT to Offset(22.5f, 41f), Motor.FINGER_RIGHT to Offset(53.5f, 41f), Motor.WRIST_MIDDLE to Offset(38f, 49.5f),
)
private val HAND = Size(63f, 59f)

/**
 * The back of the hand with its six or four motors, fingers up. A motor that runs is filled, one that is only taking
 * part in [buzz] has a thick rim. [enabled]: the ones that are switched on (Motor masks); the others are crossed out.
 */
@Composable
fun HandMap(buzz: List<Buzz>, beat: Int, enabled: Int, modifier: Modifier = Modifier, width: Dp = 50.dp, color: Color = LocalContentColor.current) {
    val part = Motor.running(buzz.fold(0) { m, b -> m or b.motors }, enabled)
    val now = if (beat == WHOLE) part else Motor.running(buzz.getOrNull(beat)?.motors ?: 0, enabled)
    Canvas(modifier.size(width, width * (HAND.height / HAND.width))) {
        scale(size.width / HAND.width, Offset.Zero) {
            hand(color)
            for ((motor, at) in if (Motor.isFour(enabled)) FOUR_SPOTS else SPOTS) when {
                enabled and motor.mask == 0 -> cross(color.copy(alpha = 0.6f), at, 2.6f, 1.8f)
                now and motor.mask != 0 -> drawCircle(color, 5f, at)
                part and motor.mask != 0 -> drawCircle(color, 4f, at, style = Stroke(2f))
                else -> drawCircle(color.copy(alpha = 0.6f), 2.4f, at, style = Stroke(1.8f))
            }
        }
    }
}

/** The same hand, large, with a switch in the place of each of its [four] or six motors. [enabled]: the ones that are on; the last one can't be switched off. */
@Composable
fun MotorSwitches(enabled: Int, four: Boolean, canChange: Boolean, onChange: (Motor, Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val unit = 4.5.dp
    Box(modifier.size(unit * HAND.width, unit * HAND.height)) {
        Canvas(Modifier.fillMaxSize()) { scale(size.width / HAND.width, Offset.Zero) { hand(c.onSurface, 0.5f) } }
        for ((motor, at) in if (four) FOUR_SPOTS else SPOTS) {
            val on = enabled and motor.mask != 0
            val place = stringResource(placeName(motor, four))
            val name = if (four) place else stringResource(if (motor in Motor.FINGERS) R.string.fingertips else R.string.wrist) + " " + place
            Box(
                Modifier.offset(unit * at.x - 24.dp, unit * at.y - 24.dp).size(48.dp).clip(Round.press)
                    .toggleable(on, enabled = canChange && enabled != motor.mask, role = Role.Switch) { onChange(motor, it) }
                    .semantics { contentDescription = name }.padding(3.dp)
                    .background(if (on && canChange) c.primary else c.surfaceContainerHighest, Round.press),
                Alignment.Center,
            ) { Icon(if (on) Signs.check else Signs.close, null, Modifier.size(18.dp), tint = if (on && canChange) c.onPrimary else c.onSurfaceVariant) }
        }
    }
}

/** Where a motor is: with six of them in its row, at the fingertips or the wrist; with [four] on the hand. */
@StringRes
fun placeName(motor: Motor, four: Boolean): Int = when {
    four && motor == Motor.FINGER_MIDDLE -> R.string.place_front
    four && motor == Motor.WRIST_MIDDLE -> R.string.place_back
    else -> listOf(R.string.place_left, R.string.place_middle, R.string.place_right)[motor.bit % 3]
}

/** Four fingers and the thumb behind the box on the back of the hand. */
private fun DrawScope.hand(line: Color, width: Float = 2.2f) {
    val pen = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawPath(
        Path().apply {
            moveTo(15f, 52.5f)
            cubicTo(8.5f, 51f, 4.6f, 44f, 2.7f, 36.6f)
            cubicTo(1.5f, 31.8f, 7.8f, 29.6f, 9.8f, 34f)
            cubicTo(11f, 37f, 12.4f, 39.6f, 15f, 41f)
        },
        line, style = pen,
    )
    for ((x, top) in listOf(17f to 8f, 28f to 2f, 39f to 4f, 50f to 10f)) {
        drawPath(
            Path().apply {
                moveTo(x, 23f)
                lineTo(x, top + 4.7f)
                arcTo(Rect(x, top, x + 9.4f, top + 9.4f), 180f, 180f, false)
                lineTo(x + 9.4f, 23f)
            },
            line, style = pen,
        )
    }
    drawRoundRect(line, Offset(15f, 23f), Size(46f, 34f), CornerRadius(5f), pen)
}
