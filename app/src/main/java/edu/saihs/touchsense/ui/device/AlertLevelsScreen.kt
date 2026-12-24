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
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.HeatLevels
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

/** The three heat levels on one scale, and the cold level; − / + change them, and [onChange] gets all four. */
@Composable
fun AlertLevelsScreen(levels: HeatLevels, status: DeviceStatus?, onChange: (HeatLevels) -> Unit, onBack: () -> Unit, contentPadding: PaddingValues = PaddingValues()) {
    val connected = status != null
    CardPage(
        contentPadding,
        top = { BackLine(stringResource(R.string.set_levels), onBack) },
        main = {
            MainCard {
                LevelBand(
                    levels.coldC, levels.cautionC, levels.warningC, levels.criticalC,
                    Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 12.dp), status?.takeIf { it.sensorOk }?.hottestC,
                )
                Text(
                    stringResource(if (connected) R.string.levels_page_desc else R.string.connect_to_change),
                    Modifier.padding(start = 22.dp, end = 22.dp, bottom = 18.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        more = {
            InfoCard {
                LevelRow(Severity.CRITICAL, levels.criticalC, connected) { onChange(levels.withCritical(it)) }
                LevelRow(Severity.WARNING, levels.warningC, connected) { onChange(levels.withWarning(it)) }
                LevelRow(Severity.CAUTION, levels.cautionC, connected) { onChange(levels.withCaution(it)) }
            }
            InfoCard { LevelRow(Severity.COLD, levels.coldC, connected) { onChange(levels.withCold(it)) } }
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
