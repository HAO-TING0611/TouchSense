package edu.saihs.touchsense.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.components.BackLine
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.InfoRow
import edu.saihs.touchsense.ui.components.LevelBand
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.severityIcon
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// Shown until the glove has sent its own; the same as the firmware's defaults.
private const val DEFAULT_CAUTION = 50f
private const val DEFAULT_WARNING = 60f
private const val DEFAULT_CRITICAL = 90f
private const val DEFAULT_COLD = 5f

/** The three heat levels on one scale, and the cold level; − / + change them and the device is updated after a short pause. */
@Composable
fun AlertLevelsScreen(
    connection: ConnectionState,
    status: DeviceStatus?,
    onSave: (caution: Float, warning: Float, critical: Float, cold: Float) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val connected = connection == ConnectionState.Connected && status != null
    var caution by remember { mutableFloatStateOf(status?.triggerC ?: DEFAULT_CAUTION) }
    var warning by remember { mutableFloatStateOf(status?.warningC ?: DEFAULT_WARNING) }
    var critical by remember { mutableFloatStateOf(status?.criticalC ?: DEFAULT_CRITICAL) }
    var cold by remember { mutableFloatStateOf(status?.coldC ?: DEFAULT_COLD) }
    var edits by remember { mutableStateOf(0) }
    // Values may arrive after the page opens; don't overwrite the user's edits.
    LaunchedEffect(status?.triggerC, status?.warningC, status?.criticalC, status?.coldC) {
        if (edits == 0 && status != null) { caution = status.triggerC; warning = status.warningC; critical = status.criticalC; cold = status.coldC }
    }
    LaunchedEffect(edits) {
        if (edits > 0) { delay(700); onSave(caution, warning, critical, cold) }
    }
    val max = GloveProtocol.LEVEL_MAX_C
    fun setCaution(v: Float) {
        caution = v.coerceIn(GloveProtocol.TRIGGER_MIN_C, GloveProtocol.TRIGGER_MAX_C)
        if (warning <= caution) warning = caution + 1
        if (critical <= warning) critical = warning + 1
        edits++
    }
    fun setWarning(v: Float) {
        warning = v.coerceIn(GloveProtocol.TRIGGER_MIN_C + 1, max - 1)
        if (caution >= warning) caution = (warning - 1).coerceAtMost(GloveProtocol.TRIGGER_MAX_C)
        if (critical <= warning) critical = warning + 1
        edits++
    }
    fun setCritical(v: Float) {
        critical = v.coerceIn(GloveProtocol.TRIGGER_MIN_C + 2, max)
        if (warning >= critical) warning = critical - 1
        if (caution >= warning) caution = (warning - 1).coerceAtMost(GloveProtocol.TRIGGER_MAX_C)
        edits++
    }

    CardPage(
        contentPadding,
        top = { BackLine(stringResource(R.string.set_levels), onBack) },
        main = {
            MainCard {
                LevelBand(cold, caution, warning, critical, Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 12.dp), status?.hottestC?.takeIf { connected && status.sensorOk })
                Text(
                    stringResource(if (connected) R.string.levels_page_desc else R.string.connect_to_change),
                    Modifier.padding(start = 22.dp, end = 22.dp, bottom = 18.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        more = {
            InfoCard {
                LevelRow(Severity.CRITICAL, critical, connected, ::setCritical)
                LevelRow(Severity.WARNING, warning, connected, ::setWarning)
                LevelRow(Severity.CAUTION, caution, connected, ::setCaution)
            }
            InfoCard {
                LevelRow(Severity.COLD, cold, connected) {
                    cold = it.coerceIn(GloveProtocol.COLD_MIN_C, GloveProtocol.COLD_MAX_C)
                    edits++
                }
            }
        },
    )
}

@Composable
private fun LevelRow(severity: Severity, value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    val tone = AppTheme.extended.severity(severity)
    val name = stringResource(severity.labelRes)
    InfoRow {
        Icon(severityIcon(severity), null, Modifier.size(24.dp), tint = tone.text)
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        StepButton(Signs.minus, stringResource(R.string.cd_lower, name), enabled) { onChange(value - 1) }
        Text("${value.roundToInt()}°", Modifier.widthIn(min = 44.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        StepButton(Signs.plus, stringResource(R.string.cd_raise, name), enabled) { onChange(value + 1) }
    }
}

/** One degree more or less. */
@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(Round.press).clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = description }
        .padding(4.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, Round.press),
    Alignment.Center,
) { Icon(icon, null, Modifier.size(20.dp), tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)) }
