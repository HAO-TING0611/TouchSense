package edu.saihs.touchsense.ui.developer

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.WifiState
import edu.saihs.touchsense.ui.detail.FRAME_H
import edu.saihs.touchsense.ui.detail.FRAME_W
import edu.saihs.touchsense.ui.detail.HeatVision
import edu.saihs.touchsense.ui.detail.ironColor
import edu.saihs.touchsense.ui.theme.AppTheme
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Rounded page sheet under the shared top bar, with a title and scrolling content. */
@Composable
private fun DeveloperPage(
    title: String,
    subtitle: String?,
    contentPadding: PaddingValues,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        Modifier.padding(top = contentPadding.calculateTopPadding()).fillMaxSize(),
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 20.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.padding(start = 4.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun Notice(text: String, action: (@Composable () -> Unit)? = null) {
    Card {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        action?.invoke()
    }
}

// ---------------------------------------------------------------- Sensor view

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SensorViewScreen(
    state: SensorViewState,
    status: DeviceStatus?,
    onTogglePause: () -> Unit,
    onSetUpWifi: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var mirror by rememberSaveable { mutableStateOf(true) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val subtitle = when {
        state.problem != null -> null
        state.paused -> stringResource(R.string.paused)
        else -> stringResource(R.string.fps, state.fps)
    }
    DeveloperPage(stringResource(R.string.sensor_view), subtitle, contentPadding) {
        when (state.problem) {
            SensorProblem.NOT_CONNECTED -> Notice(stringResource(R.string.connect_to_view))
            SensorProblem.NO_WIFI -> Notice(stringResource(R.string.sensor_need_wifi)) {
                FilledTonalButton(onClick = onSetUpWifi) { Text(stringResource(R.string.set_up_hotspot)) }
            }
            SensorProblem.NO_PERMISSION -> Notice(stringResource(R.string.sensor_need_permission)) {
                Button(onClick = { permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }) { Text(stringResource(R.string.allow)) }
            }
            null -> Unit
        }
        if (status?.sensorOk == false) Notice(stringResource(R.string.sensor_no_camera))
        if (state.problem != null) return@DeveloperPage

        val frame = state.frame
        if (frame == null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(FRAME_W / FRAME_H.toFloat())
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Text(stringResource(R.string.sensor_waiting), style = MaterialTheme.typography.bodyMedium)
                }
            }
            return@DeveloperPage
        }

        HeatVision(frame, mirror = mirror)
        // Color scale: the image is stretched between the frame's coldest and hottest pixel.
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape)
                    .background(Brush.horizontalGradient(List(8) { ironColor(it / 7f) })),
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(stringResource(R.string.temp_c_1, state.minC), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.temp_c_1, state.maxC), style = MaterialTheme.typography.labelMedium)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(stringResource(R.string.stat_min), state.minC, Modifier.weight(1f))
            StatTile(stringResource(R.string.stat_max), state.maxC, Modifier.weight(1f))
            StatTile(stringResource(R.string.stat_avg), state.avgC, Modifier.weight(1f))
            StatTile(stringResource(R.string.stat_center), state.centerC, Modifier.weight(1f))
        }
        status?.let {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(stringResource(R.string.side_left) + " · " + stringResource(R.string.peak_temp), it.peakLeftC, Modifier.weight(1f))
                StatTile(stringResource(R.string.side_right) + " · " + stringResource(R.string.peak_temp), it.peakRightC, Modifier.weight(1f))
            }
        }
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mirror_view), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = mirror, onCheckedChange = { mirror = it })
            }
        }
        FilledTonalButton(onClick = onTogglePause, modifier = Modifier.fillMaxWidth()) {
            Icon(if (state.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(if (state.paused) R.string.resume else R.string.pause))
        }
    }
}

@Composable
private fun StatTile(label: String, celsius: Float, modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(stringResource(R.string.temp_c_1, celsius), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------- Live data

@Composable
fun LiveDataScreen(state: LiveDataState, contentPadding: PaddingValues = PaddingValues()) {
    val s = state.status
    DeveloperPage(stringResource(R.string.live_data), stringResource(R.string.live_data_summary), contentPadding) {
        if (state.connection != ConnectionState.Connected || s == null) {
            Notice(stringResource(R.string.connect_to_view))
            return@DeveloperPage
        }
        val left = MaterialTheme.colorScheme.primary
        val right = MaterialTheme.colorScheme.outline
        val ext = AppTheme.extended

        // Motors
        Card {
            Text(stringResource(R.string.motors), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                MotorGauge(stringResource(R.string.side_left), s.leftMotorEnabled, s.dutyLeft, left, Modifier.weight(1f))
                MotorGauge(stringResource(R.string.side_right), s.rightMotorEnabled, s.dutyRight, right, Modifier.weight(1f))
            }
            LiveLineChart(
                title = stringResource(R.string.chart_duty),
                series = listOf(
                    Series(stringResource(R.string.side_left), left, state.samples.map { it.atMs to it.dutyLeft / 2.55f }),
                    Series(stringResource(R.string.side_right), right, state.samples.map { it.atMs to it.dutyRight / 2.55f }),
                ),
                nowMs = state.nowMs,
                fixedRange = 0f..100f,
                unit = "%",
            )
        }

        // Sensor
        Card {
            Text(stringResource(R.string.sensor), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SideReading(stringResource(R.string.side_left), s.peakLeftC, s.hotLeft, left, Modifier.weight(1f))
                SideReading(stringResource(R.string.side_right), s.peakRightC, s.hotRight, right, Modifier.weight(1f))
            }
            LiveLineChart(
                title = stringResource(R.string.chart_peak),
                series = listOf(
                    Series(stringResource(R.string.side_left), left, state.samples.map { it.atMs to it.peakLeftC }),
                    Series(stringResource(R.string.side_right), right, state.samples.map { it.atMs to it.peakRightC }),
                ),
                nowMs = state.nowMs,
                guides = listOf(s.triggerC to ext.caution.accent, s.warningC to ext.warning.accent, s.criticalC to ext.critical.accent),
                unit = "°",
            )
        }

        // Levels + flags
        Card {
            Text(stringResource(R.string.thresholds), style = MaterialTheme.typography.titleMedium)
            KeyValue(stringResource(R.string.severity_caution), stringResource(R.string.temp_c_1, s.triggerC))
            KeyValue(stringResource(R.string.severity_warning), stringResource(R.string.temp_c_1, s.warningC))
            KeyValue(stringResource(R.string.severity_critical), stringResource(R.string.temp_c_1, s.criticalC))
        }
        Card {
            Text(stringResource(R.string.flags), style = MaterialTheme.typography.titleMedium)
            val yes = stringResource(R.string.yes)
            val no = stringResource(R.string.no)
            KeyValue(stringResource(R.string.sensor_ok), if (s.sensorOk) yes else no)
            KeyValue(
                stringResource(R.string.battery),
                s.batteryPercent?.let { stringResource(R.string.battery_percent, it) } ?: stringResource(R.string.no_battery_fitted),
            )
            KeyValue(stringResource(R.string.charging), if (s.charging) yes else no)
            KeyValue(stringResource(R.string.time_synced), if (s.timeSynced) yes else no)
            KeyValue(
                stringResource(R.string.wifi_state),
                stringResource(
                    when (s.wifiState) {
                        WifiState.CONNECTED -> R.string.wifi_on_hotspot
                        WifiState.CONNECTING -> R.string.wifi_connecting_hotspot
                        WifiState.CREDENTIALS_SAVED -> R.string.wifi_saved_on_device
                        WifiState.NOT_SET_UP -> R.string.not_set_up
                    },
                ),
            )
        }
    }
}

@Composable
private fun MotorGauge(side: String, enabled: Boolean, duty: Int, color: Color, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Text(
                "  $side · " + stringResource(if (enabled) R.string.motor_on else R.string.motor_turned_off),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(stringResource(R.string.battery_percent, (duty / 2.55f).roundToInt()), style = MaterialTheme.typography.headlineSmall)
        LinearProgressIndicator(
            progress = { duty / 255f },
            modifier = Modifier.fillMaxWidth(),
            color = color,
            drawStopIndicator = {},
        )
        Text(stringResource(R.string.duty_raw, duty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SideReading(side: String, peakC: Float, hot: Int, color: Color, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Text(
                "  $side · " + stringResource(R.string.peak_temp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(stringResource(R.string.temp_c_1, peakC), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.hot_pixels) + " $hot / ${FRAME_W * FRAME_H / 2}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun KeyValue(key: String, value: String) {
    Row {
        Text(key, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

// ---------------------------------------------------------------- Chart

private data class Series(val label: String, val color: Color, val points: List<Pair<Long, Float>>)

/**
 * Scrolling line chart of the last [LiveDataViewModel.WINDOW_MS]: newest on the right.
 * [guides] are dashed horizontal lines (alert levels); they widen the range only when close to the data.
 */
@Composable
private fun LiveLineChart(
    title: String,
    series: List<Series>,
    nowMs: Long,
    unit: String,
    fixedRange: ClosedFloatingPointRange<Float>? = null,
    guides: List<Pair<Float, Color>> = emptyList(),
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val values = series.flatMap { s -> s.points.map { it.second } }
    val (lo, hi) = fixedRange?.let { it.start to it.endInclusive } ?: run {
        val dataLo = values.minOrNull() ?: 20f
        val dataHi = values.maxOrNull() ?: 40f
        // Show the caution line, and the others once the data gets within 10 °C of them.
        val shown = guides.mapIndexedNotNull { i, (v, _) -> v.takeIf { i == 0 || v - dataHi < 10f } }
        val top = maxOf(dataHi, shown.maxOrNull() ?: dataHi) + 5f
        val bottom = minOf(dataLo, 20f) - 5f
        floor(bottom / 10f) * 10f to ceil(top / 10f) * 10f
    }
    val span = (hi - lo).coerceAtLeast(1f)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            series.forEach { s ->
                Box(Modifier.padding(start = 10.dp).size(8.dp).clip(CircleShape).background(s.color))
                Text(" " + s.label, style = MaterialTheme.typography.labelSmall)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            val axisW = 32.dp.toPx()
            val plotW = size.width - axisW
            fun y(v: Float) = size.height - (v - lo) / span * size.height
            fun x(t: Long) = axisW + (1f - (nowMs - t).toFloat() / LiveDataViewModel.WINDOW_MS) * plotW

            // Horizontal grid with labels
            val steps = 4
            for (i in 0..steps) {
                val v = lo + span * i / steps
                val yy = y(v).coerceIn(0.5f, size.height - 0.5f)
                drawLine(grid, Offset(axisW, yy), Offset(size.width, yy), 1.dp.toPx())
                val text = measurer.measure("${v.roundToInt()}$unit", labelStyle)
                drawText(text, topLeft = Offset(0f, (yy - text.size.height / 2f).coerceIn(0f, size.height - text.size.height)))
            }
            // Alert levels
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
            guides.forEach { (v, c) ->
                if (v in lo..hi) drawLine(c, Offset(axisW, y(v)), Offset(size.width, y(v)), 1.5.dp.toPx(), pathEffect = dash)
            }
            // Data
            series.forEach { s ->
                if (s.points.size < 2) return@forEach
                val path = Path()
                s.points.forEachIndexed { i, (t, v) ->
                    val p = Offset(x(t).coerceAtLeast(axisW), y(v.coerceIn(lo, hi)))
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                drawPath(path, s.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
