package edu.saihs.touchsense.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.Signal
import edu.saihs.touchsense.ui.glove.GloveState
import edu.saihs.touchsense.ui.theme.AppTheme
import kotlin.math.max
import kotlin.math.min

@StringRes
fun stateName(c: ConnectionState): Int = when (c) {
    ConnectionState.Connected -> R.string.state_connected
    ConnectionState.Connecting -> R.string.state_connecting
    else -> R.string.state_offline
}

/** What a sign with [bars] of four bars says. */
@StringRes
fun signalName(bars: Int): Int = when (bars) {
    4 -> R.string.signal_strong
    3 -> R.string.signal_good
    2 -> R.string.signal_fair
    else -> R.string.signal_weak
}

/** The link, how strong it is, and the glove's battery: the same at the top of every page that shows them. */
@Composable
fun LinkSigns(g: GloveState, modifier: Modifier = Modifier) {
    val state = stringResource(stateName(g.connection))
    val battery = g.status?.batteryPercent.takeIf { g.connected }
    val bars = g.signalBars.takeIf { g.connected }
    val charging = g.status?.charging == true
    val said = listOfNotNull(
        state, bars?.let { stringResource(signalName(it)) },
        battery?.let { stringResource(if (charging) R.string.cd_battery_charging else R.string.cd_battery_percent, it) },
    ).joinToString()
    Row(modifier.clearAndSetSemantics { contentDescription = said }, Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
        val type = MaterialTheme.typography.labelLarge
        Text(state, style = type.copy(fontWeight = FontWeight.Medium), maxLines = 1)
        // Who needs larger text needs larger signs, too.
        val large = LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
        if (bars != null) SignalSign(bars, Modifier.size(19.dp * large, 14.dp * large))
        if (battery != null) {
            BatterySign(battery, charging, Modifier.size(25.dp * large, 14.dp * large))
            Text(stringResource(R.string.battery_percent, battery), style = type, maxLines = 1)
        }
    }
}

/** How well glove and phone hear each other, as the phone shows its own Wi-Fi: 1-4 bars; one is weak and gets a color. */
@Composable
fun SignalSign(bars: Int, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val ink = if (bars <= 1) AppTheme.extended.warning.line else color
    Canvas(modifier.size(19.dp, 14.dp)) {
        val u = size.width / 19
        repeat(4) { i ->
            val h = (4.4f + 3.2f * i) * u
            drawRoundRect(if (i < bars) ink else color.copy(alpha = 0.24f), Offset(i * 5.1f * u, size.height - h), Size(3.7f * u, h), CornerRadius(1.6f * u))
        }
    }
}

/** The signal in the last minutes, one value per second. Where the line is missing there was no link; below the dashed line it is weak. */
@Composable
fun SignalTrace(values: List<Int?>, modifier: Modifier = Modifier) {
    val ink = LocalContentColor.current
    val weak = AppTheme.extended.warning.line
    val faint = MaterialTheme.colorScheme.outline
    val said = values.filterNotNull().let { if (it.isEmpty()) stringResource(R.string.signal_unknown) else stringResource(R.string.signal_range, it.min(), it.max()) }
    Canvas(modifier.fillMaxWidth().height(64.dp).clearAndSetSemantics { contentDescription = said }) {
        val pen = 2.dp.toPx()
        fun y(dbm: Int) = size.height * (1 - ((dbm - LOWEST) / (HIGHEST - LOWEST)).coerceIn(0f, 1f)) * 0.92f + size.height * 0.04f
        val limit = y(Signal.WEAK_DBM)
        drawLine(faint, Offset(0f, limit), Offset(size.width, limit), 1.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))
        val step = size.width / (values.size - 1).coerceAtLeast(1)
        val style = Stroke(pen, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // One stretch after the other, each in the color of its signal.
        var i = 0
        while (i < values.size) {
            val first = values[i]
            if (first == null) { i++; continue }
            val low = first < Signal.WEAK_DBM
            val path = Path().apply { moveTo(i * step, y(first)); lineTo(i * step + 0.1f, y(first)) }
            while (++i < values.size) {
                val v = values[i] ?: break
                path.lineTo(i * step, y(v))
                if (v < Signal.WEAK_DBM != low) break
            }
            drawPath(path, if (low) weak else ink, style = style)
        }
    }
}

private const val LOWEST = -92f
private const val HIGHEST = -35f
