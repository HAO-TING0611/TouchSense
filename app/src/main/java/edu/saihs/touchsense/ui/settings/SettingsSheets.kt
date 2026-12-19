package edu.saihs.touchsense.ui.settings

import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.LocalContext
import android.os.LocaleList
import android.app.LocaleManager
import edu.saihs.touchsense.R
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.ble.BleProtocol
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.ble.SavedDevice
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Side
import edu.saihs.touchsense.model.WifiState
import kotlin.math.roundToInt

/** Which settings sheet is open. Each one holds a single topic. */
enum class SettingsSheet { MENU, STATUS, LEVELS, VIBRATION, WIFI, DEVICE, LANGUAGE, DEVELOPER }

/** Shared frame for every settings sheet: fully expanded, title + subtitle, padded content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheetFrame(
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Fully expanded only: these sheets are short. (rememberBottomSheetState replaces this in M3 1.5.)
        sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@StringRes
private fun connectionText(connection: ConnectionState, status: DeviceStatus?) = when {
    connection == ConnectionState.Connected && status?.sensorOk == false -> R.string.conn_connected_no_camera
    connection == ConnectionState.Connected -> R.string.bt_connected
    connection == ConnectionState.Connecting -> R.string.connecting
    else -> R.string.conn_not_connected
}

// ---------------------------------------------------------------- Menu (avatar)

@Composable
fun SettingsMenuSheet(
    device: SavedDevice?,
    connection: ConnectionState,
    status: DeviceStatus?,
    onOpen: (SettingsSheet) -> Unit,
    onDismiss: () -> Unit,
    languageOnly: Boolean = false,
) {
    SettingsSheetFrame(stringResource(R.string.settings), null, onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            // Before a Touch Sensor is chosen (setup page) only the language applies.
            if (languageOnly) {
                MenuRow(Icons.Rounded.Language, stringResource(R.string.language), currentLanguageLabel()) {
                    onOpen(SettingsSheet.LANGUAGE)
                }
                return@Surface
            }
            Column {
                MenuRow(
                    Icons.Rounded.Thermostat, stringResource(R.string.alert_levels),
                    status?.let {
                        stringResource(R.string.alert_levels_summary, it.triggerC.roundToInt(), it.warningC.roundToInt(), it.criticalC.roundToInt())
                    } ?: stringResource(R.string.alert_levels_hint),
                ) { onOpen(SettingsSheet.LEVELS) }
                MenuRow(
                    Icons.Rounded.Vibration, stringResource(R.string.vibration),
                    status?.let {
                        val motors = stringResource(
                            when {
                                it.leftMotorEnabled && it.rightMotorEnabled -> R.string.motors_both
                                it.leftMotorEnabled -> R.string.motors_left_only
                                it.rightMotorEnabled -> R.string.motors_right_only
                                else -> R.string.motors_off
                            },
                        )
                        stringResource(R.string.vibration_summary, it.triggerC.roundToInt(), motors)
                    } ?: stringResource(R.string.vibration_hint),
                ) { onOpen(SettingsSheet.VIBRATION) }
                MenuRow(Icons.Rounded.Wifi, stringResource(R.string.phone_hotspot), stringResource(wifiText(status?.wifiState))) {
                    onOpen(SettingsSheet.WIFI)
                }
                MenuRow(Icons.Rounded.Bluetooth, device?.name ?: stringResource(R.string.device), stringResource(connectionText(connection, status))) {
                    onOpen(SettingsSheet.DEVICE)
                }
                MenuRow(Icons.Rounded.Language, stringResource(R.string.language), currentLanguageLabel()) {
                    onOpen(SettingsSheet.LANGUAGE)
                }
                MenuRow(Icons.Rounded.Code, stringResource(R.string.developer), stringResource(R.string.developer_summary)) {
                    onOpen(SettingsSheet.DEVELOPER)
                }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        onClick = onClick,
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        supportingContent = { Text(subtitle) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) { Text(title, style = MaterialTheme.typography.titleMedium) }
}

// ---------------------------------------------------------------- Developer

/** Settings > Developer: opens the live pages. */
@Composable
fun DeveloperSheet(onSensorView: () -> Unit, onLiveData: () -> Unit, onDismiss: () -> Unit) {
    SettingsSheetFrame(stringResource(R.string.developer), null, onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column {
                MenuRow(Icons.Rounded.Videocam, stringResource(R.string.sensor_view), stringResource(R.string.sensor_view_summary), onSensorView)
                MenuRow(Icons.Rounded.Insights, stringResource(R.string.live_data), stringResource(R.string.live_data_summary), onLiveData)
            }
        }
    }
}

// ---------------------------------------------------------------- Vibration

@Composable
fun VibrationSheet(
    connection: ConnectionState,
    status: DeviceStatus?,
    onSetMotor: (Side, Boolean) -> Unit,
    onSelfTest: () -> Unit,
    onOpenLevels: () -> Unit,
    onDismiss: () -> Unit,
) {
    val connected = connection == ConnectionState.Connected && status != null
    SettingsSheetFrame(
        stringResource(R.string.vibration),
        if (connected) stringResource(R.string.vibration_desc, status?.triggerC?.roundToInt() ?: 0)
        else stringResource(R.string.connect_to_change),
        onDismiss,
    ) {
        MotorRow(stringResource(R.string.left_motor), status?.leftMotorEnabled ?: true, connected) { onSetMotor(Side.LEFT, it) }
        MotorRow(stringResource(R.string.right_motor), status?.rightMotorEnabled ?: true, connected) { onSetMotor(Side.RIGHT, it) }
        FilledTonalButton(onClick = onSelfTest, enabled = connected, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.test_motors))
        }
        OutlinedButton(onClick = onOpenLevels, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.change_alert_levels)) }
    }
}

// ---------------------------------------------------------------- Alert levels

internal const val DEFAULT_CAUTION = 50f
internal const val DEFAULT_WARNING = 70f
internal const val DEFAULT_CRITICAL = 90f

@Composable
fun AlertLevelsSheet(
    connection: ConnectionState,
    status: DeviceStatus?,
    onSave: (caution: Float, warning: Float, critical: Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val connected = connection == ConnectionState.Connected && status != null
    SettingsSheetFrame(
        stringResource(R.string.alert_levels),
        if (connected) stringResource(R.string.levels_desc) else stringResource(R.string.connect_to_change),
        onDismiss,
    ) {
        var caution by remember { mutableFloatStateOf(status?.triggerC ?: DEFAULT_CAUTION) }
        var warning by remember { mutableFloatStateOf(status?.warningC ?: DEFAULT_WARNING) }
        var critical by remember { mutableFloatStateOf(status?.criticalC ?: DEFAULT_CRITICAL) }
        // Values arrive from the device after the sheet may already be open.
        var edited by remember { mutableStateOf(false) }
        LaunchedEffect(status?.triggerC, status?.warningC, status?.criticalC) {
            if (!edited && status != null) {
                caution = status.triggerC; warning = status.warningC; critical = status.criticalC
            }
        }
        val ext = edu.saihs.touchsense.ui.theme.AppTheme.extended
        val max = BleProtocol.LEVEL_MAX_C

        // Moving one level pushes the others so caution < warning < critical stays true.
        LevelSlider(stringResource(R.string.severity_caution), caution, BleProtocol.TRIGGER_MIN_C..BleProtocol.TRIGGER_MAX_C, ext.caution, connected) {
            edited = true
            caution = it
            if (warning <= caution) warning = caution + 1
            if (critical <= warning) critical = warning + 1
        }
        LevelSlider(stringResource(R.string.severity_warning), warning, BleProtocol.TRIGGER_MIN_C + 1..max - 1, ext.warning, connected) {
            edited = true
            warning = it
            if (caution >= warning) caution = (warning - 1).coerceAtMost(BleProtocol.TRIGGER_MAX_C)
            if (critical <= warning) critical = warning + 1
        }
        LevelSlider(stringResource(R.string.severity_critical), critical, BleProtocol.TRIGGER_MIN_C + 2..max, ext.critical, connected) {
            edited = true
            critical = it
            if (warning >= critical) warning = critical - 1
            if (caution >= warning) caution = (warning - 1).coerceAtMost(BleProtocol.TRIGGER_MAX_C)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { edited = true; caution = DEFAULT_CAUTION; warning = DEFAULT_WARNING; critical = DEFAULT_CRITICAL },
                enabled = connected,
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.defaults)) }
            Button(
                onClick = { onSave(caution, warning, critical); onDismiss() },
                enabled = connected,
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.save)) }
        }
    }
}

@Composable
private fun LevelSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    tone: edu.saihs.touchsense.ui.theme.ToneColors,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = tone.container, contentColor = tone.onContainer) {
                Text(
                    label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Text(stringResource(R.string.temp_c, value.roundToInt()), style = MaterialTheme.typography.titleLarge)
        }
        @Suppress("DEPRECATION") // simple value/onValueChange form is all this needs
        Slider(
            value = value.coerceIn(range),
            onValueChange = { onChange(it.roundToInt().toFloat()) },
            valueRange = range,
            enabled = enabled,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = tone.accent,
                activeTrackColor = tone.accent,
                inactiveTrackColor = tone.container,
            ),
        )
    }
}

@Composable
private fun MotorRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

// ---------------------------------------------------------------- Wi-Fi hotspot

@StringRes
private fun wifiText(state: WifiState?) = when (state) {
    WifiState.CONNECTED -> R.string.wifi_on_hotspot
    WifiState.CONNECTING -> R.string.wifi_connecting_hotspot
    WifiState.CREDENTIALS_SAVED -> R.string.wifi_saved_on_device
    else -> R.string.not_set_up
}

@Composable
fun WifiSheet(
    connection: ConnectionState,
    status: DeviceStatus?,
    savedSsid: String?,
    onSetWifi: (String, String) -> Unit,
    onClearWifi: () -> Unit,
    onDismiss: () -> Unit,
) {
    val connected = connection == ConnectionState.Connected && status != null
    SettingsSheetFrame(
        stringResource(R.string.phone_hotspot),
        stringResource(R.string.wifi_sheet_desc, stringResource(wifiText(status?.wifiState))),
        onDismiss,
    ) {
        var ssid by rememberSaveable { mutableStateOf(savedSsid.orEmpty()) }
        var pass by rememberSaveable { mutableStateOf("") }
        // The saved name may arrive after the sheet opens (it is read from the device).
        LaunchedEffect(savedSsid) { if (ssid.isEmpty() && savedSsid != null) ssid = savedSsid }
        var showPass by rememberSaveable { mutableStateOf(false) }
        OutlinedTextField(
            ssid, { ssid = it.take(32) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.hotspot_name)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            pass, { pass = it.take(63) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.password)) }, singleLine = true,
            supportingText = { Text(stringResource(R.string.password_hint)) },
            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            trailingIcon = {
                IconButton(onClick = { showPass = !showPass }) {
                    Icon(
                        if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        stringResource(if (showPass) R.string.hide_password else R.string.show_password),
                    )
                }
            },
        )
        Button(
            onClick = { onSetWifi(ssid.trim(), pass); onDismiss() },
            enabled = connected && ssid.isNotBlank() && (pass.isEmpty() || pass.length >= 8),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(if (connected) R.string.save else R.string.connect_first)) }
        if (savedSsid != null) {
            OutlinedButton(
                onClick = { onClearWifi(); ssid = ""; pass = "" },
                enabled = connected,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.forget_hotspot, savedSsid)) }
        }
    }
}

// ---------------------------------------------------------------- Device

@Composable
fun DeviceInfoSheet(
    device: SavedDevice?,
    connection: ConnectionState,
    status: DeviceStatus?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit,
) {
    SettingsSheetFrame(device?.name ?: stringResource(R.string.device), stringResource(connectionText(connection, status)), onDismiss) {
        device?.let {
            Text(stringResource(R.string.device_address, it.address), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (connection == ConnectionState.Disconnected) {
            FilledTonalButton(onClick = onConnect, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.connect)) }
        }
        OutlinedButton(onClick = { onClearHistory(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.clear_alert_history))
        }
        Button(
            onClick = onDisconnect,
            modifier = Modifier.fillMaxWidth(),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) { Text(stringResource(R.string.disconnect)) }
        Text(
            stringResource(R.string.disconnect_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------- Component status (Online badge)

private enum class Health { OK, WARN, OFF }

private data class ComponentRow(val icon: ImageVector, val name: String, val detail: String, val health: Health)

@Composable
fun StatusSheet(
    device: SavedDevice?,
    connection: ConnectionState,
    status: DeviceStatus?,
    info: BleProtocol.DeviceInfo?,
    userDisconnected: Boolean,
    onOpen: (SettingsSheet) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val connected = connection == ConnectionState.Connected
    val s = status.takeIf { connected }
    val unknown = stringResource(R.string.unknown_offline)

    val turnedOff = stringResource(R.string.motor_turned_off)
    val ready = stringResource(R.string.ready)
    val vibrating = stringResource(R.string.motor_vibrating)
    fun motor(enabled: Boolean?, duty: Int?) = when {
        enabled == null -> unknown to Health.OFF
        !enabled -> turnedOff to Health.WARN
        (duty ?: 0) > 0 -> vibrating.format(((duty ?: 0) / 2.55f).roundToInt()) to Health.OK
        else -> ready to Health.OK
    }
    val (leftText, leftHealth) = motor(s?.leftMotorEnabled, s?.dutyLeft)
    val (rightText, rightHealth) = motor(s?.rightMotorEnabled, s?.dutyRight)

    val rows = listOf(
        ComponentRow(
            Icons.Rounded.Bluetooth, stringResource(R.string.bluetooth),
            when {
                connected -> stringResource(R.string.bt_connected_to, device?.name ?: "")
                connection == ConnectionState.Connecting -> stringResource(R.string.connecting)
                userDisconnected -> stringResource(R.string.bt_disconnected_by_you)
                else -> stringResource(R.string.conn_not_connected)
            },
            when (connection) { ConnectionState.Connected -> Health.OK; ConnectionState.Connecting -> Health.WARN; else -> Health.OFF },
        ),
        ComponentRow(
            Icons.Rounded.Thermostat, stringResource(R.string.thermal_camera),
            when {
                s == null -> unknown
                s.sensorOk -> stringResource(R.string.camera_working, maxOf(s.peakLeftC, s.peakRightC).roundToInt())
                else -> stringResource(R.string.camera_not_found)
            },
            when { s == null -> Health.OFF; s.sensorOk -> Health.OK; else -> Health.WARN },
        ),
        ComponentRow(Icons.Rounded.Vibration, stringResource(R.string.left_motor), leftText, leftHealth),
        ComponentRow(Icons.Rounded.Vibration, stringResource(R.string.right_motor), rightText, rightHealth),
        ComponentRow(
            Icons.Rounded.Wifi, stringResource(R.string.wifi_hotspot),
            if (s == null) unknown
            else stringResource(wifiText(s.wifiState)) + (info?.savedSsid?.let { " ($it)" } ?: "") + (info?.ip?.let { " · $it" } ?: ""),
            when (s?.wifiState) {
                WifiState.CONNECTED -> Health.OK
                WifiState.CONNECTING, WifiState.CREDENTIALS_SAVED -> Health.WARN
                else -> Health.OFF
            },
        ),
        ComponentRow(
            Icons.Rounded.BatteryStd, stringResource(R.string.battery),
            when {
                s == null -> unknown
                s.batteryPercent == null -> stringResource(R.string.no_battery_fitted)
                s.charging -> stringResource(R.string.battery_charging, s.batteryPercent)
                else -> stringResource(R.string.battery_percent, s.batteryPercent)
            },
            when { s?.batteryPercent == null -> Health.OFF; s.batteryPercent < 20 -> Health.WARN; else -> Health.OK },
        ),
        ComponentRow(
            Icons.Rounded.Schedule, stringResource(R.string.clock),
            when {
                s == null -> unknown
                s.timeSynced -> stringResource(R.string.clock_synced)
                else -> stringResource(R.string.clock_not_synced)
            },
            when { s == null -> Health.OFF; s.timeSynced -> Health.OK; else -> Health.WARN },
        ),
    )

    SettingsSheetFrame(
        stringResource(R.string.device_status),
        device?.name,
        onDismiss,
    ) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(vertical = 8.dp)) {
                rows.forEach { StatusRow(it) }
            }
        }
        if (!connected) {
            FilledTonalButton(onClick = { onOpen(SettingsSheet.DEVICE) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.connection_options))
            }
        }
        if (device != null) {
            Button(
                onClick = { onDismiss(); onDisconnect() },
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) { Text(stringResource(R.string.disconnect)) }
        }
    }
}

@Composable
private fun StatusRow(row: ComponentRow) {
    val ext = edu.saihs.touchsense.ui.theme.AppTheme.extended
    val dot = when (row.health) {
        Health.OK -> ext.active.accent
        Health.WARN -> ext.warning.accent
        Health.OFF -> ext.inactive.accent
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(row.icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.titleSmall)
            Text(row.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.foundation.layout.Box(
            Modifier
                .padding(start = 4.dp)
                .size(10.dp)
                .clip(CircleShape)
                .background(dot)
                .semantics { contentDescription = row.health.name.lowercase() },
        )
    }
}

// ---------------------------------------------------------------- Language

/** App languages: null tag = follow the system. */
private val LANGUAGES = listOf(null to R.string.language_system, "en" to R.string.language_en, "zh-TW" to R.string.language_zh_tw)

private fun appLocaleTag(context: android.content.Context): String? =
    context.getSystemService(LocaleManager::class.java).applicationLocales.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()

@Composable
internal fun currentLanguageLabel(): String {
    val tag = appLocaleTag(LocalContext.current)
    return stringResource(LANGUAGES.firstOrNull { it.first == tag }?.second ?: R.string.language_system)
}

@Composable
fun LanguageSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val current = appLocaleTag(context)
    SettingsSheetFrame(stringResource(R.string.language), null, onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(vertical = 8.dp)) {
                LANGUAGES.forEach { (tag, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = tag == current, role = Role.RadioButton) {
                                // Android saves the choice and recreates the activity in the new language.
                                context.getSystemService(LocaleManager::class.java).applicationLocales =
                                    if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                                onDismiss()
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = tag == current, onClick = null)
                        Text(stringResource(label), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 16.dp))
                    }
                }
            }
        }
    }
}
