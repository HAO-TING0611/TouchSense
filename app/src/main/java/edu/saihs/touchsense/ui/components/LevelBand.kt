package edu.saihs.touchsense.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.roundToInt

/** One stretch of the band. [limit]: the temperature at which it begins, or for the cold one ends. */
private class Zone(val name: String, val limit: Float?, val from: Float, val to: Float, val ground: Color, val ink: Color)

/** Every zone is at least this wide, in degrees, or its name would not fit. */
private const val LEAST = 32f

/**
 * All temperatures from cold to dangerous on one band, with the limits where the glove begins to warn. Wider means more
 * degrees, but not to scale. [value]: the temperature now.
 */
@Composable
fun LevelBand(coldC: Float, cautionC: Float, warningC: Float, criticalC: Float, modifier: Modifier = Modifier, value: Float? = null) {
    val ext = AppTheme.extended
    val c = MaterialTheme.colorScheme
    @Composable
    fun zone(s: Severity, limit: Float, from: Float, to: Float) = ext.severity(s).let { Zone(stringResource(s.labelRes), limit, from, to, it.solid, it.onSolid) }
    val zones = listOf(
        zone(Severity.COLD, coldC, coldC - 15, coldC),
        Zone(stringResource(R.string.level_calm), null, coldC, cautionC, c.surfaceContainerHighest, c.onSurface),
        zone(Severity.CAUTION, cautionC, cautionC, warningC),
        zone(Severity.WARNING, warningC, warningC, criticalC),
        zone(Severity.CRITICAL, criticalC, criticalC, criticalC + 15),
    )
    val widths = zones.map { LEAST + (it.to - it.from).coerceAtLeast(0f) * 0.6f }
    val said = zones.filter { it.limit != null }.map { stringResource(R.string.level_from, it.name, it.limit!!.roundToInt()) }.joinToString()
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = said }) {
        if (value != null) {
            val at by animateFloatAsState(place(value, zones, widths), MaterialTheme.motionScheme.slowSpatialSpec(), label = "marker")
            val ink = LocalContentColor.current
            Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                val half = 7.dp.toPx()
                val x = (at * size.width).coerceIn(half, size.width - half)
                drawPath(Path().apply { moveTo(x - half, 0f); lineTo(x + half, 0f); lineTo(x, size.height); close() }, ink)
            }
        }
        BoxWithConstraints {
            val room = widths.map { maxWidth * (it / widths.sum()) - SIDE * 2 }
            val names = fitting(zones.map { it.name.split(' ') }, room, MaterialTheme.typography.labelSmall, 12f)
            val numbers = fitting(zones.map { z -> listOf(z.limit?.let { "${it.roundToInt()}°" }.orEmpty()) }, room, MaterialTheme.typography.titleMedium, 17f)
            Row(Modifier.fillMaxWidth().clip(Round.info).height(IntrinsicSize.Min)) { zones.forEachIndexed { i, z ->
                Column(
                    Modifier.weight(widths[i]).fillMaxHeight().background(z.ground).padding(horizontal = SIDE, vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    // The limit of the cold zone is at its end.
                    horizontalAlignment = if (i == 0) Alignment.End else Alignment.Start,
                ) {
                    Text(z.name, style = names, color = z.ink, maxLines = 2, textAlign = if (i == 0) TextAlign.End else TextAlign.Start)
                    Text(z.limit?.let { "${it.roundToInt()}°" }.orEmpty(), style = numbers, color = z.ink, maxLines = 1, softWrap = false)
                }
            } }
        }
    }
}

private val SIDE = 6.dp

/** [style] in the largest size, up to [most], in which each of the [words] fits into the [room] of its zone: one size for all, and no break inside a word. */
@Composable
private fun fitting(words: List<List<String>>, room: List<Dp>, style: TextStyle, most: Float): TextStyle {
    val measurer = rememberTextMeasurer()
    val large = style.copy(fontSize = most.sp, letterSpacing = 0.sp)
    val fits = with(LocalDensity.current) {
        words.zip(room).minOf { (all, w) -> w / all.maxOf { measurer.measure(it, large, softWrap = false).size.width }.coerceAtLeast(1).toDp() }
    }
    return large.copy(fontSize = (most * fits.coerceIn(0.5f, 1f)).sp, lineHeight = 1.2.em)
}

/** Where [t] is on the band, 0-1. */
private fun place(t: Float, zones: List<Zone>, widths: List<Float>): Float {
    val i = zones.indexOfLast { t >= it.from }.coerceAtLeast(0)
    val z = zones[i]
    val inside = if (z.to > z.from) ((t - z.from) / (z.to - z.from)).coerceIn(0f, 1f) else 0f
    return (widths.take(i).sum() + inside * widths[i]) / widths.sum()
}
