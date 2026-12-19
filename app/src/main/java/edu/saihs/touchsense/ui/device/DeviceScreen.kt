package edu.saihs.touchsense.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.ble.BleProtocol
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.ble.SavedDevice
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.WifiState
import edu.saihs.touchsense.ui.components.GroupCard
import edu.saihs.touchsense.ui.components.PageHeader
import edu.saihs.touchsense.ui.components.SectionLabel
import edu.saihs.touchsense.ui.components.SettingsRow
import edu.saihs.touchsense.ui.settings.SettingsSheet
import edu.saihs.touchsense.ui.settings.currentLanguageLabel
import edu.saihs.touchsense.ui.theme.AppTheme
import kotlin.math.roundToInt

private enum class Health { OK, WARN, OFF }

private data class Tile(val icon: ImageVector, val label: String, val value: String, val health: Health)

/** Device page: the sensor, the health of each part, and every setting grouped by what it affects. */
@Composable
fun DeviceScreen(
    device: SavedDevice?,
    connection: ConnectionState,
    status: DeviceStatus?,
    info: BleProtocol.DeviceInfo?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenLevels: () -> Unit,
    onOpenSheet: (SettingsSheet) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val connected = connection == ConnectionState.Connected
    val s = status.takeIf { connected }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(top = 16.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader(stringResource(R.string.device))

        DeviceCard(device, connection, s, onConnect, onDisconnect)

        HealthGrid(connection, s)

        SectionLabel(stringResource(R.string.alerts))
        GroupCard {
            SettingsRow(
                Icons.Rounded.Tune, stringResource(R.string.alert_levels),
                s?.let { stringResource(R.string.levels_value, it.triggerC.roundToInt(), it.warningC.roundToInt(), it.criticalC.roundToInt()) },
                onOpenLevels,
            )
            Divider()
            SettingsRow(
                Icons.Rounded.Vibration, stringResource(R.string.vibration),
                s?.let {
                    val motors = stringResource(
                        when {
                            it.leftMotorEnabled && it.rightMotorEnabled -> R.string.motors_short_both
                            it.leftMotorEnabled -> R.string.motors_short_left
                            it.rightMotorEnabled -> R.string.motors_short_right
                            else -> R.string.motors_short_off
                        },
                    )
                    stringResource(R.string.vibration_value, it.triggerC.roundToInt(), motors)
                },
                { onOpenSheet(SettingsSheet.VIBRATION) },
            )
        }

        SectionLabel(stringResource(R.string.section_more))
        GroupCard {
            SettingsRow(
                Icons.Rounded.Wifi, stringResource(R.string.phone_hotspot),
                info?.savedSsid ?: stringResource(R.string.not_set_up),
                { onOpenSheet(SettingsSheet.WIFI) },
            )
            Divider()
            SettingsRow(Icons.Rounded.Language, stringResource(R.string.language), currentLanguageLabel(), { onOpenSheet(SettingsSheet.LANGUAGE) })
            Divider()
            SettingsRow(Icons.Rounded.Code, stringResource(R.string.developer), null, { onOpenSheet(SettingsSheet.DEVELOPER) })
        }
    }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(start = 64.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun DeviceCard(device: SavedDevice?, connection: ConnectionState, s: DeviceStatus?, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val ext = AppTheme.extended
    val connected = connection == ConnectionState.Connected
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(if (connected) ext.active.container else ext.inactive.container),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (connected) Icons.Rounded.Sensors else Icons.Rounded.SensorsOff, null,
                        tint = if (connected) ext.active.accent else ext.inactive.onContainer,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(device?.name ?: stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (connected) ext.active.accent else ext.inactive.accent))
                        Text(
                            stringResource(
                                when (connection) {
                                    ConnectionState.Connected -> R.string.val_connected
                                    ConnectionState.Connecting -> R.string.connecting
                                    else -> R.string.conn_not_connected
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(s?.batteryPercent?.let { "$it%" } ?: "—", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold))
                    Text(stringResource(R.string.battery), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val pct = s?.batteryPercent
            LinearProgressIndicator(
                progress = { (pct ?: 0) / 100f },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = if (pct != null && pct < 20) ext.warning.accent else MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.primaryContainer,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            if (device != null) {
                if (connected || connection == ConnectionState.Connecting) {
                    TextButton(onClick = onDisconnect, colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.disconnect), modifier = Modifier.padding(start = 6.dp))
                    }
                } else {
                    TextButton(onClick = onConnect) {
                        Icon(Icons.Rounded.Bluetooth, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.connect), modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthGrid(connection: ConnectionState, s: DeviceStatus?) {
    val unknown = "—"
    fun motor(enabled: Boolean?, duty: Int?): Pair<Int?, Health> = when {
        enabled == null -> null to Health.OFF
        !enabled -> R.string.val_off to Health.WARN
        (duty ?: 0) > 0 -> R.string.val_vibrating to Health.OK
        else -> R.string.ready to Health.OK
    }
    val (lm, lh) = motor(s?.leftMotorEnabled, s?.dutyLeft)
    val (rm, rh) = motor(s?.rightMotorEnabled, s?.dutyRight)
    val tiles = listOf(
        Tile(
            Icons.Rounded.Thermostat, stringResource(R.string.tile_camera),
            when { s == null -> unknown; s.sensorOk -> stringResource(R.string.val_working); else -> stringResource(R.string.val_not_found) },
            when { s == null -> Health.OFF; s.sensorOk -> Health.OK; else -> Health.WARN },
        ),
        Tile(Icons.Rounded.Vibration, stringResource(R.string.left_motor), lm?.let { stringResource(it) } ?: unknown, lh),
        Tile(Icons.Rounded.Vibration, stringResource(R.string.right_motor), rm?.let { stringResource(it) } ?: unknown, rh),
        Tile(
            Icons.Rounded.Wifi, stringResource(R.string.tile_hotspot),
            when (s?.wifiState) {
                null -> unknown
                WifiState.CONNECTED -> stringResource(R.string.val_connected)
                WifiState.CONNECTING -> stringResource(R.string.connecting)
                WifiState.CREDENTIALS_SAVED -> stringResource(R.string.ready)
                WifiState.NOT_SET_UP -> stringResource(R.string.not_set_up)
            },
            when (s?.wifiState) {
                WifiState.CONNECTED -> Health.OK
                WifiState.CONNECTING, WifiState.CREDENTIALS_SAVED -> Health.WARN
                else -> Health.OFF
            },
        ),
        Tile(
            Icons.Rounded.Schedule, stringResource(R.string.clock),
            when { s == null -> unknown; s.timeSynced -> stringResource(R.string.val_synced); else -> stringResource(R.string.val_not_synced) },
            when { s == null -> Health.OFF; s.timeSynced -> Health.OK; else -> Health.WARN },
        ),
        Tile(
            Icons.Rounded.Bluetooth, stringResource(R.string.bluetooth),
            stringResource(
                when (connection) {
                    ConnectionState.Connected -> R.string.val_connected
                    ConnectionState.Connecting -> R.string.val_searching
                    else -> R.string.val_off
                },
            ),
            when (connection) { ConnectionState.Connected -> Health.OK; ConnectionState.Connecting -> Health.WARN; else -> Health.OFF },
        ),
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { HealthTile(it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun HealthTile(t: Tile, modifier: Modifier = Modifier) {
    val ext = AppTheme.extended
    val dot = when (t.health) { Health.OK -> ext.active.accent; Health.WARN -> ext.warning.accent; Health.OFF -> ext.inactive.accent }
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(t.icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                Box(Modifier.weight(1f))
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot).semantics { contentDescription = t.health.name.lowercase() })
            }
            Text(t.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
