package edu.saihs.touchsense.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.data.SensingMode
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.WifiState
import edu.saihs.touchsense.ui.alerts.EmptyAlerts
import edu.saihs.touchsense.ui.components.AlertRow
import edu.saihs.touchsense.ui.components.HeatScale
import edu.saihs.touchsense.ui.components.SampleData
import edu.saihs.touchsense.ui.components.outlined
import edu.saihs.touchsense.ui.components.severityIcon
import edu.saihs.touchsense.ui.components.severityName
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.ToneColors
import edu.saihs.touchsense.ui.theme.TouchSenseTheme
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    state: HomeUiState,
    onModeChange: (SensingMode) -> Unit,
    onAlertClick: (Alert) -> Unit,
    onSeeAllAlerts: () -> Unit,
    onDeviceClick: () -> Unit,
    onReconnect: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(top = 16.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        DeviceChip(state.deviceName, state.connection, state.status?.batteryPercent, onDeviceClick)

        ModeSwitch(state.mode, onModeChange)

        AnimatedContent(state.mode, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "mode") { mode ->
            when (mode) {
                SensingMode.TEMPERATURE -> LiveHeatCard(state.connection, state.status, onReconnect)
                SensingMode.SHARP -> SharpCard()
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(stringResource(R.string.stat_alerts_7d), "${state.weekCount}", null, Modifier.weight(1f))
            StatTile(
                stringResource(R.string.stat_peak_week),
                state.weekPeakC?.let { "${it.roundToInt()}°" } ?: "—",
                state.weekPeakC?.let { AppTheme.extended.critical.onContainer },
                Modifier.weight(1f),
            )
            StatTile(stringResource(R.string.battery), state.status?.batteryPercent?.let { "$it%" } ?: "—", null, Modifier.weight(1f))
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.recent_alerts),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                    modifier = Modifier.weight(1f),
                )
                if (state.recent.isNotEmpty()) {
                    TextButton(onClick = onSeeAllAlerts) {
                        Text(stringResource(R.string.see_all))
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp))
                    }
                }
            }
            when {
                state.recent.isNotEmpty() -> state.recent.forEach { AlertRow(it, { onAlertClick(it) }) }
                state.loaded -> EmptyAlerts(Modifier.fillMaxWidth())
            }
        }
    }
}

// ---------------------------------------------------------------- Device chip

@Composable
private fun DeviceChip(name: String?, connection: ConnectionState, battery: Int?, onClick: () -> Unit) {
    val connected = connection == ConnectionState.Connected
    val ext = AppTheme.extended
    Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Row(
            Modifier.padding(start = 6.dp, end = 18.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(38.dp).clip(CircleShape).background(if (connected) ext.active.container else ext.inactive.container),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (connected) Icons.Rounded.Sensors else Icons.Rounded.SensorsOff, null, Modifier.size(20.dp),
                    tint = if (connected) ext.active.accent else ext.inactive.onContainer,
                )
            }
            Column {
                Text(name ?: stringResource(R.string.app_name), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (connected) ext.active.accent else ext.inactive.accent))
                    val text = when (connection) {
                        ConnectionState.Connected -> stringResource(R.string.val_connected) + (battery?.let { " · $it%" } ?: "")
                        ConnectionState.Connecting -> stringResource(R.string.connecting)
                        else -> stringResource(R.string.conn_not_connected)
                    }
                    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Mode switch

@Composable
private fun ModeSwitch(mode: SensingMode, onChange: (SensingMode) -> Unit) {
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ModeButton(Icons.Rounded.Thermostat, stringResource(R.string.mode_temperature), mode == SensingMode.TEMPERATURE, { onChange(SensingMode.TEMPERATURE) }, Modifier.weight(1f))
        ModeButton(Icons.Rounded.ContentCut, stringResource(R.string.mode_sharp), mode == SensingMode.SHARP, { onChange(SensingMode.SHARP) }, Modifier.weight(1f))
    }
}

/** Big card per sensing mode: filled when selected, outlined otherwise. */
@Composable
private fun ModeButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) c.primary else c.surfaceContainerLowest, label = "bg")
    val fg by animateColorAsState(if (selected) c.onPrimary else c.onSurface, label = "fg")
    val shape = RoundedCornerShape(28.dp)
    Column(
        modifier
            .height(156.dp)
            .clip(shape)
            .background(bg)
            .then(if (selected) Modifier else Modifier.outlined(c.outlineVariant, shape = shape))
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(16.dp),
    ) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(if (selected) c.onPrimary else c.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(28.dp), tint = if (selected) c.primary else c.onPrimaryContainer) }
        Spacer(Modifier.weight(1f))
        Text(label, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 21.sp), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            stringResource(if (selected) R.string.mode_in_use else R.string.mode_tap_to_switch),
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) fg.copy(alpha = 0.85f) else c.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------- Live heat

private fun levelOf(t: Float, s: DeviceStatus): Severity? = when {
    t >= s.criticalC -> Severity.CRITICAL
    t >= s.warningC -> Severity.WARNING
    t >= s.triggerC -> Severity.CAUTION
    else -> null
}

/** Live hottest-spot temperature, what it means, and how far it is from the next level. */
@Composable
private fun LiveHeatCard(connection: ConnectionState, status: DeviceStatus?, onReconnect: () -> Unit) {
    val ext = AppTheme.extended
    val connected = connection == ConnectionState.Connected
    val s = status.takeIf { connected }
    val hottest = s?.takeIf { it.sensorOk }?.let { maxOf(it.peakLeftC, it.peakRightC) }
    val level = if (s != null && hottest != null) levelOf(hottest, s) else null
    val tone: ToneColors = when {
        hottest == null -> ext.inactive
        level == null -> ext.active
        else -> ext.severity(level)
    }
    val container by animateColorAsState(if (hottest == null) MaterialTheme.colorScheme.surfaceContainerLowest else tone.container, label = "heat")
    Surface(
        onClick = onReconnect,
        // Only tappable when the link is down; "Connecting" is already trying.
        enabled = connection != ConnectionState.Connected && connection != ConnectionState.Connecting,
        shape = RoundedCornerShape(32.dp),
        color = container,
        contentColor = tone.onContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    when {
                        hottest == null -> Icons.Rounded.SensorsOff
                        level == null -> Icons.Rounded.CheckCircle
                        else -> severityIcon(level)
                    },
                    null, Modifier.size(20.dp), tint = tone.accent,
                )
                Text(
                    when {
                        connection == ConnectionState.Connecting -> stringResource(R.string.connecting)
                        !connected -> stringResource(R.string.hero_offline)
                        hottest == null -> stringResource(R.string.hero_waiting)
                        level == Severity.CRITICAL -> stringResource(R.string.level_critical)
                        level == Severity.WARNING -> stringResource(R.string.level_warning)
                        level == Severity.CAUTION -> stringResource(R.string.level_caution)
                        else -> stringResource(R.string.level_safe)
                    }.uppercase(),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                    letterSpacing = 1.sp,
                )
            }
            if (hottest != null) {
                Text(
                    "${hottest.roundToInt()}°C",
                    style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.ExtraBold, fontSize = 64.sp, lineHeight = 68.sp),
                )
            }
            Text(
                when (connection) {
                    ConnectionState.Connected -> stringResource(R.string.hottest_spot_live)
                    ConnectionState.Connecting -> stringResource(R.string.hero_waiting)
                    else -> stringResource(R.string.hero_tap_reconnect)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = tone.onContainer.copy(alpha = 0.8f),
            )
            if (s != null) {
                HeatScale(hottest, s.triggerC, s.warningC, s.criticalC)
                if (hottest != null) {
                    Text(
                        when (level) {
                            null -> stringResource(R.string.below_caution, (s.triggerC - hottest).roundToInt(), s.triggerC.roundToInt())
                            else -> {
                                val base = when (level) { Severity.CRITICAL -> s.criticalC; Severity.WARNING -> s.warningC; Severity.CAUTION -> s.triggerC }
                                stringResource(R.string.above_level, (hottest - base).roundToInt(), stringResource(severityName(level)).lowercase())
                            }
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun SharpCard() {
    Surface(
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.ContentCut, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Text(stringResource(R.string.sharp_title), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold))
            Text(stringResource(R.string.sharp_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, valueColor: Color?, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold), color = valueColor ?: MaterialTheme.colorScheme.onSurface)
        }
    }
}

private val previewStatus = DeviceStatus(
    batteryPercent = 75, charging = false, sensorOk = true, timeSynced = true,
    wifiState = WifiState.CONNECTED, dutyLeft = 0, dutyRight = 0, peakLeftC = 34f, peakRightC = 28f,
    triggerC = 50f, leftMotorEnabled = true, rightMotorEnabled = true, hotLeft = 0, hotRight = 0,
    warningC = 70f, criticalC = 90f,
)

@Preview(showSystemUi = true)
@Composable
private fun HomePreview() = TouchSenseTheme(dynamicColor = false) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        HomeScreen(
            HomeUiState(ConnectionState.Connected, previewStatus, "Touch Sensor-3F2A", SensingMode.TEMPERATURE, SampleData.alerts.take(2), 5, 100f, loaded = true),
            {}, {}, {}, {}, {},
        )
    }
}
