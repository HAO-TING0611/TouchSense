package edu.saihs.touchsense.ui.detail

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.fusion.Palettes
import edu.saihs.touchsense.fusion.ThermalMap
import edu.saihs.touchsense.link.Heat
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.max
import kotlin.math.roundToInt

/** The image is drawn this many times larger, with smooth steps between its values. */
private const val SCALE = 8
private const val OPAQUE = 0xFF shl 24

/** Iron palette color for [t] in 0..1 (for legends). */
private fun ironColor(t: Float) = Color(Palettes.iron[(t * 255).toInt().coerceIn(0, 255)] or OPAQUE)

/** Renders a 32x24 thermal frame (°C x100) in the iron palette, which spreads over [range]. */
private fun renderThermal(frame: ShortArray, range: IntRange): Bitmap {
    require(frame.size == Heat.PIXELS)
    val temps = FloatArray(frame.size) { frame[it] / 100f }
    val lo = range.first / 100f
    val span = max(range.last / 100f - lo, 0.5f)
    val w = Heat.WIDTH * SCALE
    val h = Heat.HEIGHT * SCALE
    val px = IntArray(w * h) { i ->
        val t = ThermalMap.sample(temps, (i % w + 0.5f) / SCALE - 0.5f, (i / w + 0.5f) / SCALE - 0.5f)
        Palettes.iron[((t - lo) / span * 255).toInt().coerceIn(0, 255)] or OPAQUE
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}

/** The coldest and the hottest temperature by the glove's rule (°C x100): one bad pixel does not count. */
internal fun measuredRange(frame: ShortArray): IntRange = Heat(frame).run { cold..peak }

/** The pixel at the upper end of [range], or at the lower one for the [coldest]. */
internal fun markedPixel(frame: ShortArray, range: IntRange, coldest: Boolean): Int = frame.indexOf((if (coldest) range.first else range.last).toShort())

/** A thermal image, and below it which color is how hot. [range]: from the coldest to the hottest (°C x100); every pixel counts unless told otherwise. */
@Composable
fun HeatVision(frame: ShortArray, modifier: Modifier = Modifier, range: IntRange = frame.min()..frame.max(), markColdest: Boolean = false) = Column(modifier) {
    HeatImage(frame, range, markColdest)
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        val type = MaterialTheme.typography.labelMedium
        Text("${(range.first / 100f).roundToInt()}°", style = type)
        Spacer(Modifier.weight(1f).height(8.dp).background(Brush.horizontalGradient(List(8) { ironColor(it / 7f) }), Round.press))
        Text("${(range.last / 100f).roundToInt()}°", style = type)
    }
}

/** With a ring around the hottest pixel, or around the coldest one for a cold alert. */
@Composable
private fun HeatImage(frame: ShortArray, range: IntRange, markColdest: Boolean) {
    val image = remember(frame, range) { renderThermal(frame, range).asImageBitmap() }
    val mark = remember(frame, range, markColdest) { markedPixel(frame, range, markColdest) }
    val description = stringResource(R.string.cd_thermal_image)
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(Heat.WIDTH / Heat.HEIGHT.toFloat())
            .semantics { contentDescription = description },
    ) {
        drawImage(
            image,
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            dstOffset = IntOffset.Zero,
            filterQuality = FilterQuality.Medium,
        )
        val c = Offset((mark % Heat.WIDTH + 0.5f) * size.width / Heat.WIDTH, (mark / Heat.WIDTH + 0.5f) * size.height / Heat.HEIGHT)
        drawCircle(Color.Black.copy(alpha = 0.5f), 7.dp.toPx(), c, style = Stroke(3.dp.toPx()))
        drawCircle(Color.White, 7.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
    }
}
