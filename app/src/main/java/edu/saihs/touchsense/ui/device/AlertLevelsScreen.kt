package edu.saihs.touchsense.ui.device

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.ble.BleProtocol
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.components.CircleIconButton
import edu.saihs.touchsense.ui.components.GroupCard
import edu.saihs.touchsense.ui.components.HeatScale
import edu.saihs.touchsense.ui.components.SectionLabel
import edu.saihs.touchsense.ui.components.SettingsRow
import edu.saihs.touchsense.ui.components.SeverityBadge
import edu.saihs.touchsense.ui.components.severityName
import edu.saihs.touchsense.ui.settings.DEFAULT_CAUTION
import edu.saihs.touchsense.ui.settings.DEFAULT_CRITICAL
import edu.saihs.touchsense.ui.settings.DEFAULT_WARNING
import edu.saihs.touchsense.ui.theme.AppTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** All three alert levels on one scale; − / + change them and the device is updated after a short pause. */
@Composable
fun AlertLevelsScreen(
    connection: ConnectionState,
    status: DeviceStatus?,
    onSave: (caution: Float, warning: Float, critical: Float) -> Unit,
    onBack: () -> Unit,
    onOpenVibration: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val connected = connection == ConnectionState.Connected && status != null
    var caution by remember { mutableFloatStateOf(status?.triggerC ?: DEFAULT_CAUTION) }
    var warning by remember { mutableFloatStateOf(status?.warningC ?: DEFAULT_WARNING) }
    var critical by remember { mutableFloatStateOf(status?.criticalC ?: DEFAULT_CRITICAL) }
    var edits by remember { mutableStateOf(0) }
    // Values may arrive after the page opens; don't overwrite the user's edits.
    LaunchedEffect(status?.triggerC, status?.warningC, status?.criticalC) {
        if (edits == 0 && status != null) { caution = status.triggerC; warning = status.warningC; critical = status.criticalC }
    }
    LaunchedEffect(edits) {
        if (edits > 0) { delay(700); onSave(caution, warning, critical) }
    }
    val max = BleProtocol.LEVEL_MAX_C
    fun setCaution(v: Float) {
        caution = v.coerceIn(BleProtocol.TRIGGER_MIN_C, BleProtocol.TRIGGER_MAX_C)
        if (warning <= caution) warning = caution + 1
        if (critical <= warning) critical = warning + 1
        edits++
    }
    fun setWarning(v: Float) {
        warning = v.coerceIn(BleProtocol.TRIGGER_MIN_C + 1, max - 1)
        if (caution >= warning) caution = (warning - 1).coerceAtMost(BleProtocol.TRIGGER_MAX_C)
        if (critical <= warning) critical = warning + 1
        edits++
    }
    fun setCritical(v: Float) {
        critical = v.coerceIn(BleProtocol.TRIGGER_MIN_C + 2, max)
        if (warning >= critical) warning = critical - 1
        if (caution >= warning) caution = (warning - 1).coerceAtMost(BleProtocol.TRIGGER_MAX_C)
        edits++
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(top = 16.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircleIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back), onBack)
            Text(stringResource(R.string.alert_levels), style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold))
        }
        Text(
            stringResource(if (connected) R.string.levels_page_desc else R.string.connect_to_change),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HeatScale(null, caution, warning, critical)

        GroupCard {
            LevelRow(Severity.CAUTION, caution, connected, ::setCaution)
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            LevelRow(Severity.WARNING, warning, connected, ::setWarning)
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            LevelRow(Severity.CRITICAL, critical, connected, ::setCritical)
        }

        SectionLabel(stringResource(R.string.vibration))
        GroupCard {
            SettingsRow(Icons.Rounded.Vibration, stringResource(R.string.vibrate_from), stringResource(R.string.vibrate_from_value, caution.roundToInt()), onOpenVibration)
            HorizontalDivider(Modifier.padding(start = 64.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SettingsRow(
                Icons.Rounded.Tune, stringResource(R.string.motors),
                status?.let {
                    stringResource(
                        when {
                            it.leftMotorEnabled && it.rightMotorEnabled -> R.string.motors_short_both
                            it.leftMotorEnabled -> R.string.motors_short_left
                            it.rightMotorEnabled -> R.string.motors_short_right
                            else -> R.string.motors_short_off
                        },
                    )
                },
                onOpenVibration,
            )
        }
    }
}

@Composable
private fun LevelRow(severity: Severity, value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    val tone = AppTheme.extended.severity(severity)
    val name = stringResource(severityName(severity))
    Row(
        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SeverityBadge(severity, size = 36.dp)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = tone.onContainer)
            Text(stringResource(R.string.from_c, value.roundToInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLowest, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onChange(value - 1) }, enabled = enabled, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Remove, stringResource(R.string.cd_lower, name), Modifier.size(18.dp))
                }
                Text(
                    "${value.roundToInt()}°",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(44.dp),
                )
                IconButton(onClick = { onChange(value + 1) }, enabled = enabled, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Add, stringResource(R.string.cd_raise, name), Modifier.size(18.dp), tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
