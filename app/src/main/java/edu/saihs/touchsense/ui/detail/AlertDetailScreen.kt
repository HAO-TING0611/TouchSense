package edu.saihs.touchsense.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.buzzOf
import edu.saihs.touchsense.ui.components.BackLine
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.HandMap
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.NoteRow
import edu.saihs.touchsense.ui.components.Number
import edu.saihs.touchsense.ui.components.PlainIconButton
import edu.saihs.touchsense.ui.components.SampleData
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TwoNumbers
import edu.saihs.touchsense.ui.components.fullTimestamp
import edu.saihs.touchsense.ui.components.rememberBeat
import edu.saihs.touchsense.ui.components.rememberDateTexts
import edu.saihs.touchsense.ui.glove.codeOf
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.TouchSenseTheme
import kotlin.math.roundToInt

/** One alert: what it was, where, when, and what the hand felt. [motors]: the ones the glove has (Motor masks). */
@Composable
fun AlertDetailScreen(alert: Alert?, motors: Int = Motor.SIX, onBack: () -> Unit = {}, onDelete: () -> Unit = {}, contentPadding: PaddingValues = PaddingValues()) {
    val word = alert?.let { stringResource(it.severity.labelRes) }
    CardPage(
        contentPadding,
        top = { BackLine(word.orEmpty(), onBack) { if (alert != null) PlainIconButton(Signs.delete, stringResource(R.string.delete_alert), onDelete) } },
        main = {
            if (alert != null) MainCard {
                val sharp = alert.severity == Severity.SHARP
                val cold = alert.severity == Severity.COLD
                val tone = AppTheme.extended.severity(alert.severity).text
                val image = alert.snapshot?.takeIf { it.size == FRAME_W * FRAME_H }
                if (image != null && !sharp) HeatVision(image, markColdest = cold)
                TwoNumbers(top = if (image != null && !sharp) 8.dp else 20.dp) {
                    if (sharp) {
                        Number(stringResource(alert.hazard?.labelRes ?: R.string.severity_sharp), null, word.orEmpty(), tone)
                        alert.distanceMm?.let { Number("${(it / 10f).roundToInt()}", stringResource(R.string.unit_cm), stringResource(R.string.away)) }
                    } else {
                        Number("${alert.maxTempC.roundToInt()}°", null, word.orEmpty(), tone)
                        Number(stringResource(alert.side.labelRes), null, stringResource(if (cold) R.string.fact_coldest else R.string.fact_hottest))
                    }
                }
                if (image == null && !sharp) Text(
                    stringResource(R.string.no_thermal_image), Modifier.padding(start = 22.dp, end = 22.dp, bottom = 18.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        more = {
            if (alert != null) InfoCard {
                NoteRow(fullTimestamp(alert.timestampMillis, rememberDateTexts()), null) { Box(Modifier.width(50.dp), Alignment.Center) { Icon(Signs.clock, null, Modifier.size(24.dp)) } }
                val buzz = remember(alert.severity) { buzzOf(alert.severity) }
                NoteRow(stringResource(R.string.felt_then), stringResource(codeOf(alert.severity))) { HandMap(buzz, rememberBeat(buzz), motors) }
            }
        },
    )
}

@Preview(showSystemUi = true)
@Composable
private fun DetailPreview() = TouchSenseTheme { AlertDetailScreen(SampleData.alerts.first()) }

@Preview(showSystemUi = true)
@Composable
private fun DetailNoSnapshotPreview() = TouchSenseTheme { AlertDetailScreen(SampleData.alerts[1]) }
