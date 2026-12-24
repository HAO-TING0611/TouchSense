package edu.saihs.touchsense.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.glove.Part
import edu.saihs.touchsense.ui.theme.AppTheme

/** How a part of the glove is drawn. */
enum class PartLook {
    FINE,
    /** In red and struck out. */
    BROKEN,
    /** Dashed: the glove switched it off itself. */
    RESTING,
    /** Faint: nobody knows. */
    UNKNOWN,
}

/*
 * The glove from above, fingers to the right: battery at the wrist, the box with the motors under it on the back of the
 * hand, the sensors over the knuckles. Drawn after the assembly renders; units of the drawing, scaled to the width.
 */
private const val WIDTH = 380f
private const val HEIGHT = 142f

private const val FAINT = 0.3f
private val PEN = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val BOLD = Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val DASHED = Stroke(2.2f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.6f, 4f)))

/** The whole glove; what does not work is marked at its place. [motors]: the ones switched on (Motor masks); the others are crossed out. */
@Composable
fun GloveDrawing(looks: (Part) -> PartLook, battery: Int?, motors: Int, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val percentStyle = MaterialTheme.typography.titleMedium
    val c = MaterialTheme.colorScheme
    val pen = Pen(looks, LocalContentColor.current, AppTheme.extended.critical.line)
    val low = AppTheme.extended.warning
    val full = c.primaryContainer
    val onFull = c.onPrimaryContainer
    Spacer(
        modifier.fillMaxWidth().aspectRatio(WIDTH / HEIGHT).drawWithCache {
            val u = size.width / WIDTH
            val percent = battery?.let { measurer.fit("$it%", percentStyle, 58 * u, 28 * u) }
            onDrawBehind {
                scale(u, Offset.Zero) {
                    translate(0f, -3f) {
                        arm(pen)
                        battery(pen, battery, if (battery != null && battery < LOW_BATTERY) low.container else full)
                        box(pen, motors)
                        head(pen)
                    }
                }
                percent?.let { drawText(it, if (battery < LOW_BATTERY) low.onContainer else onFull, Offset(61 * u - it.size.width / 2f, 72 * u - it.size.height / 2f)) }
            }
        },
    )
}

/** How wide a drawing beside a message is, so that the texts of several messages begin below each other. */
val SIGN_WIDTH = 62.dp

/** The head with the three sensors, small, beside a message about one of them: the glove page's model, seen from the same side. */
@Composable
fun SensorHeadSign(looks: (Part) -> PartLook, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val card = c.surfaceContainerLowest
    val bad = AppTheme.extended.critical.line
    val known = SensorHead.WINDOWS.any { looks(it.part) != PartLook.UNKNOWN }
    val ink = LocalContentColor.current.let { if (known) it else lerp(card, it, 0.35f) }
    val head = remember { SensorHead() }
    Canvas(modifier.size(SIGN_WIDTH, 40.dp)) {
        scale(size.width / 62, Offset.Zero) {
            // Light from above: the lid has the color of the card, the front and the side lie in the shade.
            drawPath(head.outline, Brush.linearGradient(listOf(card, c.surfaceDim), Offset(49.2f, 14.9f), Offset(52.9f, 20.7f)))
            drawPath(head.seam, lerp(card, ink, 0.45f), style = Stroke(1.1f))
            drawPath(head.front, c.surfaceContainerLow)
            drawPath(head.outline, ink, style = HEAD_PEN)
            drawPath(head.front, ink, style = HEAD_PEN)
            for (w in head.windows) {
                val look = looks(w.part)
                val color = when (look) { PartLook.BROKEN -> bad; PartLook.RESTING -> lerp(card, ink, 0.6f); else -> ink }
                drawPath(w.frame, if (look == PartLook.BROKEN) bad else card)
                drawPath(w.frame, color, style = if (look == PartLook.RESTING) HEAD_DASHED else HEAD_PEN)
                if (look == PartLook.BROKEN) drawPath(w.cross, card, style = HEAD_PEN) else drawPath(w.lens, color)
            }
        }
    }
}

private val HEAD_PEN = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val HEAD_DASHED = Stroke(1.7f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.6f, 3f)))

/**
 * The lines of the sensor head on a field of 62 x 40. Everything is drawn flat on its front, in mm from the middle, with the
 * measures of the model; [VIEW] then turns the front to where one sees it on the glove page, a little from the side and from
 * above. The three openings are larger than they really are, or nobody could tell them apart here.
 */
private class SensorHead {
    class Window(val part: Part, val frame: Path, val lens: Path, val cross: Path)

    val front = flat { addRoundRect(RoundRect(FRONT, CornerRadius(ROUND))) }

    /** The front and what is seen of the body behind it: from the corner at the top left over the back edge to the one at the bottom right. */
    val outline = flat {
        val back = BACK * 24f
        arcTo(corner(-1, -1, back), SPLIT + 180, 90 - SPLIT, true)
        arcTo(corner(1, -1, back), 270f, 90f, false)
        arcTo(corner(1, 1, back), 0f, SPLIT, false)
        arcTo(corner(1, 1), SPLIT, 90 - SPLIT, false)
        arcTo(corner(-1, 1), 90f, 90f, false)
        arcTo(corner(-1, -1), 180f, SPLIT, false)
        close()
    }

    /** Where the front meets the cover. */
    val seam = flat {
        val behind = BACK * 9f
        moveTo(FRONT.left + ROUND + behind.x, FRONT.top + behind.y)
        arcTo(corner(1, -1, behind), 270f, 90f, false)
        arcTo(corner(1, 1, behind), 0f, 90f, false)
    }

    val windows = WINDOWS.map { w ->
        val middle = w.at.center
        Window(
            w.part, flat { addRoundRect(RoundRect(w.at, CornerRadius(w.round))) }, flat { w.lenses.forEach { addOval(Rect(middle + Offset(it, 0f), w.lens)) } },
            flat { for (k in listOf(-1, 1)) { moveTo(middle.x - 2.8f, middle.y - 2.8f * k); lineTo(middle.x + 2.8f, middle.y + 2.8f * k) } },
        )
    }

    /** An opening of the front: its frame, how round it is, and the lenses in it. */
    class Opening(val part: Part, val at: Rect, val round: Float, val lens: Float, val lenses: List<Float>)

    companion object {
        private val FRONT = Rect(-42.8f, -17.7f, 42.8f, 17.7f)
        private const val ROUND = 7f
        val WINDOWS = listOf(
            Opening(Part.CAMERA, Rect(Offset(-8f, -1f), 7f), 3f, 3.2f, listOf(0f)),
            Opening(Part.DISTANCE, Rect(21.4f, -13.4f, 39.2f, 0.2f), 2.4f, 1.9f, listOf(-4f, 4f)),
            Opening(Part.THERMAL, Rect(Offset(31.5f, 8.6f), 6.1f), 6.1f, 1.9f, listOf(0f)),
        )
        /** One mm to the back, as it looks on the front. */
        private val BACK = Offset(0.532f, -0.412f)
        /** The angle on a round corner where the front's edge ends and the body begins. */
        private const val SPLIT = 52.2f
        private val VIEW = Matrix().apply {
            values[Matrix.ScaleX] = 0.618f; values[Matrix.SkewY] = 0.1124f; values[Matrix.ScaleY] = 0.658f
            values[Matrix.TranslateX] = 27.06f; values[Matrix.TranslateY] = 22.54f
        }

        private fun flat(draw: Path.() -> Unit) = Path().apply { draw(); transform(VIEW) }

        /** The circle in the corner at the left (-1) or right (1), top (-1) or bottom (1). */
        private fun corner(x: Int, y: Int, move: Offset = Offset.Zero) = Rect(Offset(x * (FRONT.right - ROUND), y * (FRONT.bottom - ROUND)) + move, ROUND)
    }
}

private class Pen(val looks: (Part) -> PartLook, val ink: Color, val bad: Color) {
    fun of(part: Part) = when (looks(part)) { PartLook.FINE -> ink; PartLook.BROKEN -> bad; PartLook.RESTING -> ink.copy(alpha = 0.6f); PartLook.UNKNOWN -> ink.copy(alpha = FAINT) }
    fun style(part: Part) = when (looks(part)) { PartLook.BROKEN -> BOLD; PartLook.RESTING -> DASHED; else -> PEN }
}

/** As large as [style] unless it would not fit: this text is inside the drawing, which does not grow with the phone's text size. */
private fun TextMeasurer.fit(text: String, style: TextStyle, width: Float, height: Float): TextLayoutResult {
    val laid = measure(text, style, softWrap = false)
    val k = minOf(1f, width / laid.size.width, height / laid.size.height)
    return if (k == 1f) laid else measure(text, style.copy(fontSize = style.fontSize * k, lineHeight = style.lineHeight * k), softWrap = false)
}

private fun DrawScope.arm(pen: Pen) {
    val c = pen.ink.copy(alpha = FAINT)
    fun line(build: Path.() -> Unit) = drawPath(Path().apply(build), c, style = PEN)
    line { moveTo(2f, 40f); cubicTo(60f, 40f, 118f, 49f, 166f, 51f) }
    line { moveTo(2f, 110f); cubicTo(60f, 110f, 118f, 101f, 166f, 99f) }
    // Index, middle, ring and little finger: a right hand seen from the back.
    for ((top, bottom, end) in listOf(Triple(38f, 54f, 350f), Triple(58f, 75f, 368f), Triple(79f, 95f, 356f), Triple(99f, 113f, 329f))) {
        val r = (bottom - top) / 2
        line { moveTo(308f, top); lineTo(end - r, top); arcTo(Rect(end - 2 * r, top, end, bottom), -90f, 180f, false); lineTo(308f, bottom) }
    }
}

private fun DrawScope.battery(pen: Pen, percent: Int?, fill: Color) {
    val c = pen.of(Part.BATTERY)
    drawPath(Path().apply { moveTo(98f, 72f); cubicTo(130f, 72f, 135f, 64f, 166f, 66f) }, if (pen.looks(Part.BATTERY) == PartLook.BROKEN) pen.ink else c, style = PEN)
    percent?.let { drawRoundRect(fill, Offset(29.5f, 55.5f), Size(63f * it.coerceIn(12, 100) / 100, 39f), CornerRadius(6.5f)) }
    drawRoundRect(c, Offset(24f, 50f), Size(74f, 50f), CornerRadius(11f), pen.style(Part.BATTERY))
    if (pen.looks(Part.BATTERY) == PartLook.BROKEN) strike(c, Offset(61f, 75f), 12f)
}

/** Where the motors are in the box. Left column at the wrist, right column at the fingers; the hand's left side is at the top. */
private val BOX_SPOTS = Motor.entries.associateWith { Offset(if (it in Motor.WRIST) 187f else 252f, listOf(41f, 75f, 109f)[it.bit % 3]) }
private val FOUR_BOX_SPOTS = mapOf(
    Motor.FINGER_LEFT to Offset(209f, 41f), Motor.FINGER_MIDDLE to Offset(252f, 75f), Motor.FINGER_RIGHT to Offset(209f, 109f), Motor.WRIST_MIDDLE to Offset(187f, 75f),
)

private fun DrawScope.box(pen: Pen, motors: Int) {
    val c = pen.of(Part.MOTORS)
    drawRoundRect(c, Offset(166f, 22f), Size(102f, 106f), CornerRadius(16f), PEN)
    drawRoundRect(pen.of(Part.DISPLAY), Offset(221f, 60f), Size(17f, 30f), CornerRadius(4f), pen.style(Part.DISPLAY))
    if (pen.looks(Part.DISPLAY) == PartLook.BROKEN) strike(pen.bad, Offset(229.5f, 75f), 9f)
    for ((motor, at) in if (Motor.isFour(motors)) FOUR_BOX_SPOTS else BOX_SPOTS) {
        if (motors and motor.mask != 0) drawCircle(c, 6.6f, at, style = PEN) else cross(c.copy(alpha = c.alpha * 0.6f), at, 4.4f, 2.2f)
    }
}

private fun DrawScope.head(pen: Pen) {
    val known = listOf(Part.THERMAL, Part.DISTANCE, Part.CAMERA).any { pen.looks(it) != PartLook.UNKNOWN }
    drawRoundRect(if (known) pen.ink else pen.ink.copy(alpha = FAINT), Offset(277f, 28f), Size(31f, 94f), CornerRadius(10f), PEN)
    sensor(Part.THERMAL, Offset(292.5f, 47f), pen)
    sensor(Part.DISTANCE, Offset(292.5f, 71f), pen)
    sensor(Part.CAMERA, Offset(292.5f, 97f), pen)
}

/** A ring: thermal camera. Two bars: distance sensor. A ring with a dot: camera. */
private fun DrawScope.sensor(part: Part, at: Offset, pen: Pen) {
    val c = pen.of(part)
    val style = pen.style(part)
    when (part) {
        Part.THERMAL -> drawCircle(c, 6.6f, at, style = style)
        Part.DISTANCE -> for (d in listOf(-3.2f, 3.2f)) drawLine(c, at + Offset(-6.5f, d), at + Offset(6.5f, d), style.width, StrokeCap.Round, style.pathEffect)
        else -> { drawCircle(c, 7.6f, at, style = style); if (pen.looks(part) != PartLook.BROKEN) drawCircle(c, 2.7f, at) }
    }
    if (pen.looks(part) == PartLook.BROKEN) strike(c, at, if (part == Part.DISTANCE) 9f else 5f)
}

private fun DrawScope.strike(c: Color, at: Offset, r: Float) = drawLine(c, at + Offset(-r, r), at + Offset(r, -r), 3.2f, StrokeCap.Round)

fun DrawScope.cross(color: Color, at: Offset, r: Float, pen: Float) {
    drawLine(color, at + Offset(-r, -r), at + Offset(r, r), pen, StrokeCap.Round)
    drawLine(color, at + Offset(r, -r), at + Offset(-r, r), pen, StrokeCap.Round)
}

/**
 * Whether the pictures of camera and thermal camera lie exactly on each other: two frames that meet, or that are apart
 * as long as nobody has measured the glove.
 */
@Composable
fun CalibrationSign(measured: Boolean, modifier: Modifier = Modifier) {
    val ink = LocalContentColor.current
    val other = MaterialTheme.colorScheme.primary
    Canvas(modifier.size(52.dp, 33.dp)) {
        scale(size.width / 54, Offset.Zero) {
            val d = if (measured) 0f else 5f
            drawRoundRect(ink, Offset(10f + d, 4f + d * 0.3f), Size(34f, 24f), CornerRadius(6f), PEN)
            drawRoundRect(other, Offset(10f - d, 5f + d * 0.6f), Size(34f, 24f), CornerRadius(6f), DASHED)
            drawCircle(ink, 2.7f, Offset(27f + d, 16f + d * 0.3f))
        }
    }
}

/** Below this the glove begins to switch parts off. */
const val LOW_BATTERY = 20
