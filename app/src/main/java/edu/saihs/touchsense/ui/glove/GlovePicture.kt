package edu.saihs.touchsense.ui.glove

import android.graphics.Paint
import android.graphics.RectF
import android.icu.text.ListFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Box as Place
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.scene.HeatMark
import edu.saihs.touchsense.scene.Outside
import edu.saihs.touchsense.scene.Scene
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.severityIcon
import edu.saihs.touchsense.ui.theme.LightExtendedColors
import edu.saihs.touchsense.ui.theme.Round
import edu.saihs.touchsense.ui.theme.ToneColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The glove's picture with everything that is marked on it. The marks follow the rules in scene/Scene.kt: a white
 * frame is what the hand is reaching for (only its corners while it is farther than [DeviceStatus.nearCm]), heat and
 * cold are tinted and outlined, sharp objects get a purple frame.
 *
 * [labels]: how many labels at most. [topRight]: the room in that corner, in dp, that something else needs.
 */
@Composable
fun GlovePicture(p: MarkedPicture, lens: Lens, status: DeviceStatus?, labels: Int, modifier: Modifier = Modifier, topRight: Size = Size.Zero) {
    val marks = marksOf(p.scene, status).take(labels)
    val language = LocalConfiguration.current.locales[0]
    val description = if (marks.isEmpty()) stringResource(R.string.cd_glove_picture)
        else stringResource(R.string.cd_glove_picture_marks, ListFormatter.getInstance(language).format(marks.map { it.text }))
    // Not the status itself: it changes several times a second, and each time what is cached below would be built again.
    val nearMm = (status?.nearCm ?: 0) * 10
    Box(modifier.clipToBounds().semantics { contentDescription = description }) {
        Spacer(Modifier.fillMaxSize().drawWithCache {
            val w = size.width
            val h = size.height
            fun onView(points: FloatArray, map: (Float) -> Float) = FloatArray(points.size) { map(points[it]) * if (it % 2 == 0) w else h }
            val mesh = onView(lens.grid) { it }
            val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
            val whole = RectF(lens.place(0f) * w, lens.place(0f) * h, lens.place(1f) * w, lens.place(1f) * h)
            fun pen(color: Color, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = width; this.color = color.toArgb() }
            val under = pen(UNDER, 5.dp.toPx())
            val outlines = p.scene.heat.filter { it.outline.isNotEmpty() }
                .map { onView(it.outline, lens::place) to pen(LightExtendedColors.severity(it.severity).accent, 2.5.dp.toPx()) }
            onDrawBehind {
                drawIntoCanvas { c ->
                    c.nativeCanvas.drawBitmapMesh(p.bitmap, Lens.COLUMNS, Lens.ROWS, mesh, 0, null, 0, smooth)
                    p.tint?.let { c.nativeCanvas.drawBitmap(it, null, whole, smooth) }
                    for ((lines, _) in outlines) c.nativeCanvas.drawLines(lines, under)
                    for ((lines, pen) in outlines) c.nativeCanvas.drawLines(lines, pen)
                }
                // Felt by the thermal camera, but without an outline: a small frame shows where.
                for (mark in p.scene.heat) if (mark.outline.isEmpty() && mark !== p.scene.target?.heat) frame(rect(mark.box, lens, size), LightExtendedColors.severity(mark.severity).accent, closed = true)
                for (mark in p.scene.sharp) frame(rect(mark.box, lens, size), LightExtendedColors.sharp.accent, closed = true)
                p.scene.target?.let { t ->
                    val near = t.distanceMm != null && t.distanceMm <= nearMm
                    frame(rect(t.box, lens, size), if (t.hazard != null) LightExtendedColors.sharp.accent else Color.White, closed = near || t.hazard != null)
                }
            }
        })
        Layout({ marks.forEach { Label(it) } }, Modifier.fillMaxSize().clearAndSetSemantics {}) { measurables, constraints ->
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            val placed = measurables.map { it.measure(Constraints()) }
            val taken = listOf(Rect(w - topRight.width.dp.toPx(), 0f, w, topRight.height.dp.toPx()))
            val spots = placeTags(
                placed.mapIndexed { i, it -> Tag(it.width.toFloat(), it.height.toFloat(), rect(marks[i].place, lens, Size(w, h), 8.dp.toPx())) },
                Size(w, h), 6.dp.toPx(), taken,
            )
            layout(constraints.maxWidth, constraints.maxHeight) {
                placed.forEachIndexed { i, it -> spots[i]?.let { s -> it.place(s.x.roundToInt(), s.y.roundToInt()) } }
            }
        }
    }
}

/** Under every line, so that it stands out on any picture. */
private val UNDER = Color.Black.copy(alpha = 0.45f)

/** Where [b] is drawn, kept off the picture's edges so that its frame stays visible. */
internal fun rect(b: Place, lens: Lens, size: Size, inset: Float = 0f): Rect {
    val m = max(inset, min(size.width, size.height) * 0.035f)
    // Not coerceIn: at the last edge rounding can put its lower limit above the upper one, and then it throws.
    fun start(v: Float, side: Float) = (lens.place(v) * side).coerceAtMost(side - 4 * m).coerceAtLeast(m)
    fun end(v: Float, side: Float, start: Float) = (lens.place(v) * side).coerceAtMost(side - m).coerceAtLeast(start + 3 * m)
    val left = start(b.left, size.width)
    val top = start(b.top, size.height)
    return Rect(left, top, end(b.right, size.width, left), end(b.bottom, size.height, top))
}

private fun DrawScope.frame(r: Rect, color: Color, closed: Boolean) {
    val round = min(12.dp.toPx(), min(r.width, r.height) / 4)
    val arm = max(round, min(26.dp.toPx(), min(r.width, r.height) / 3))
    val path = Path().apply {
        if (closed) addRoundRect(RoundRect(r, CornerRadius(round)))
        else for ((x, dx) in listOf(r.left to 1f, r.right to -1f)) for ((y, dy) in listOf(r.top to 1f, r.bottom to -1f)) {
            moveTo(x, y + dy * arm)
            lineTo(x, y + dy * round)
            quadraticTo(x, y, x + dx * round, y)
            lineTo(x + dx * arm, y)
        }
    }
    drawPath(path, UNDER, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

// ---------------------------------------------------------------- Labels

/** One label: what it says, and where the thing is that it names. */
private class Mark(val text: String, val icon: ImageVector?, val ground: Color, val ink: Color, val place: Place) {
    constructor(text: String, icon: ImageVector?, tone: ToneColors, place: Place) : this(text, icon, tone.container, tone.onContainer, place)
}

/** Not a danger: white, like the frame it belongs to. */
private val PLAIN = Color.White to Color(0xFF0B2E3A)

/** The labels, the most important first: sharp objects, then temperatures, then the name of what is in reach. */
@Composable
private fun marksOf(scene: Scene, status: DeviceStatus?): List<Mark> {
    val out = ArrayList<Mark>()
    val sharp = LightExtendedColors.sharp
    val target = scene.target
    val heat = target?.heat?.let { "${degrees(it, scene, status)}°" }
    if (target?.hazard != null) out += Mark(listOfNotNull(stringResource(target.thing?.labelRes ?: target.hazard.labelRes), heat).joinToString(" "), Signs.sharp, sharp, target.box)
    for (s in scene.sharp) out += Mark(stringResource(s.thing?.labelRes ?: s.hazard.labelRes), Signs.sharp, sharp, s.box)
    if (target != null && target.hazard == null && target.heat != null) {
        out += Mark("${stringResource(target.thing?.labelRes ?: R.string.thing_object)} $heat", severityIcon(target.heat.severity), LightExtendedColors.severity(target.heat.severity), target.box)
    }
    for (h in scene.heat) if (h !== target?.heat) out += Mark("${degrees(h, scene, status)}°", severityIcon(h.severity), LightExtendedColors.severity(h.severity), h.box)
    scene.outside?.let { out += Mark("${it.peakC.roundToInt()}°", arrow(it), LightExtendedColors.severity(it.severity), Place(it.x, it.y, it.x, it.y)) }
    if (target != null && target.hazard == null && target.heat == null) {
        // How far away it is stands next to the picture, unless something else is nearer.
        val cm = target.distanceMm?.takeIf { !target.nearest }?.let { stringResource(R.string.value_cm, (it / 10f).roundToInt()) }
        out += Mark(listOfNotNull(stringResource(target.thing?.labelRes ?: R.string.thing_object), cm).joinToString(" "), null, PLAIN.first, PLAIN.second, target.box)
    }
    return out
}

/** The most dangerous place gets the number that stands next to the picture, or the two would differ by a degree. */
private fun degrees(h: HeatMark, scene: Scene, status: DeviceStatus?): Int {
    val shown = status?.let { if (h.severity == Severity.COLD) it.coldestC else it.hottestC }
    val first = h === scene.heat.firstOrNull { (it.severity == Severity.COLD) == (h.severity == Severity.COLD) }
    return (if (shown != null && first && scene.outside == null && abs(shown - h.peakC) < 5) shown else h.peakC).roundToInt()
}

/** By the longer way from the middle: the place itself can lie a hair inside the edge. */
internal fun arrow(o: Outside): ImageVector {
    val dx = o.x - 0.5f
    val dy = o.y - 0.5f
    return if (abs(dx) >= abs(dy)) { if (dx < 0) Signs.left else Signs.right } else { if (dy < 0) Signs.up else Signs.down }
}

@Composable
private fun Label(m: Mark) {
    Row(
        Modifier.heightIn(min = 26.dp).background(m.ground, Round.label).padding(start = if (m.icon == null) 9.dp else 6.dp, end = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (m.icon != null) Icon(m.icon, null, Modifier.size(16.dp), tint = m.ink)
        Text(m.text, style = MaterialTheme.typography.labelMedium, color = m.ink, maxLines = 1)
    }
}
