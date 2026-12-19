package edu.saihs.touchsense.ui.detail

import edu.saihs.touchsense.R
import androidx.compose.ui.res.stringResource
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.min

const val FRAME_W = 32
const val FRAME_H = 24

/** Iron palette, same stops as the original web dashboard. */
private val ironLut: IntArray = run {
    val stops = arrayOf(
        intArrayOf(0, 0, 0), intArrayOf(32, 0, 96), intArrayOf(128, 0, 128), intArrayOf(220, 40, 40),
        intArrayOf(255, 150, 0), intArrayOf(255, 230, 60), intArrayOf(255, 255, 255),
    )
    IntArray(256) { i ->
        val t = i / 255f * (stops.size - 1)
        val k = min(floor(t).toInt(), stops.size - 2)
        val f = t - k
        val c = IntArray(3) { j -> (stops[k][j] + (stops[k + 1][j] - stops[k][j]) * f).toInt() }
        (0xFF shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2]
    }
}

/** Iron palette color for [t] in 0..1 (for legends). */
fun ironColor(t: Float): Color = Color(ironLut[(t * 255).toInt().coerceIn(0, 255)])

/**
 * Renders a 32x24 thermal frame (°C x100) bilinearly upscaled with the iron palette,
 * plus a ring on the hottest pixel. [mirror] flips it to match the wearer's view.
 */
fun renderThermal(frame: ShortArray, scale: Int = 8, mirror: Boolean = true): Bitmap {
    require(frame.size == FRAME_W * FRAME_H)
    var lo = Float.MAX_VALUE
    var hi = -Float.MAX_VALUE
    val temps = FloatArray(frame.size) { frame[it] / 100f }.onEach { lo = min(lo, it); hi = maxOf(hi, it) }
    val span = maxOf(hi - lo, 0.5f)
    val w = FRAME_W * scale
    val h = FRAME_H * scale
    val px = IntArray(w * h)
    for (y in 0 until h) {
        val fy = ((y + 0.5f) / scale - 0.5f).coerceIn(0f, FRAME_H - 1f)
        val y0 = min(fy.toInt(), FRAME_H - 2)
        val dy = fy - y0
        for (x in 0 until w) {
            val fx = ((x + 0.5f) / scale - 0.5f).coerceIn(0f, FRAME_W - 1f)
            val x0 = min(fx.toInt(), FRAME_W - 2)
            val dx = fx - x0
            val i = y0 * FRAME_W + x0
            val t = temps[i] * (1 - dx) * (1 - dy) + temps[i + 1] * dx * (1 - dy) +
                temps[i + FRAME_W] * (1 - dx) * dy + temps[i + FRAME_W + 1] * dx * dy
            val v = ((t - lo) / span * 255).toInt().coerceIn(0, 255)
            px[y * w + (if (mirror) w - 1 - x else x)] = ironLut[v]
        }
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}

/** Index of the hottest pixel in display coordinates (x, y), after mirroring. */
fun hottestPixel(frame: ShortArray, mirror: Boolean = true): Pair<Int, Int> {
    val i = frame.indices.maxBy { frame[it] }
    val x = i % FRAME_W
    return (if (mirror) FRAME_W - 1 - x else x) to i / FRAME_W
}

@Composable
fun HeatVision(frame: ShortArray, modifier: Modifier = Modifier, mirror: Boolean = true) {
    val image = remember(frame, mirror) { renderThermal(frame, mirror = mirror).asImageBitmap() }
    val hot = remember(frame, mirror) { hottestPixel(frame, mirror) }
    val description = stringResource(R.string.cd_thermal_image)
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(FRAME_W / FRAME_H.toFloat())
            .clip(RoundedCornerShape(24.dp))
            .semantics { contentDescription = description },
    ) {
        drawImage(
            image,
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            dstOffset = IntOffset.Zero,
            filterQuality = FilterQuality.Medium,
        )
        val c = Offset((hot.first + 0.5f) * size.width / FRAME_W, (hot.second + 0.5f) * size.height / FRAME_H)
        drawCircle(Color.Black.copy(alpha = 0.5f), 7.dp.toPx(), c, style = Stroke(3.dp.toPx()))
        drawCircle(Color.White, 7.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
    }
}
