package edu.saihs.touchsense.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.theme.AppTheme
import java.time.LocalDate
import kotlin.math.roundToInt

/** One alert in a line: what it was, where, and when, in the [words] of the list. [dayKnown]: the day already stands above the list. */
@Composable
fun AlertRow(alert: Alert, words: DateTexts, today: LocalDate, onClick: () -> Unit, modifier: Modifier = Modifier, dayKnown: Boolean = false) = InfoRow(modifier, onClick) {
    val c = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val sharp = alert.severity == Severity.SHARP
    val name = stringResource(alert.severity.labelRes)
    Icon(severityIcon(alert.severity), null, Modifier.size(22.dp), tint = AppTheme.extended.severity(alert.severity).text)
    // With large text the place goes below the name.
    FlowRow(Modifier.weight(1f), Arrangement.spacedBy(10.dp), Arrangement.Center, Alignment.CenterVertically) {
        Text(if (sharp) alert.hazard?.let { stringResource(it.labelRes) } ?: name else "$name ${alert.maxTempC.roundToInt()}°", style = type.titleMedium)
        Text(
            if (sharp) alert.distanceMm?.let { stringResource(R.string.value_cm, (it / 10f).roundToInt()) }.orEmpty() else stringResource(alert.side.labelRes),
            style = type.bodySmall, color = c.onSurfaceVariant,
        )
    }
    Text(shortWhen(alert.timestampMillis, words, today, dayKnown), style = type.bodySmall, color = c.onSurfaceVariant, maxLines = 1)
}
