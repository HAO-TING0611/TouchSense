package edu.saihs.touchsense.ui.detail

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import edu.saihs.touchsense.ui.components.CircleIconButton
import edu.saihs.touchsense.ui.components.GroupCard
import edu.saihs.touchsense.ui.components.handName
import edu.saihs.touchsense.ui.components.severityIcon
import edu.saihs.touchsense.ui.components.severityName
import kotlin.math.roundToInt

import edu.saihs.touchsense.ui.components.rememberDateTexts
import edu.saihs.touchsense.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.ui.components.SampleData
import edu.saihs.touchsense.ui.components.formatTemp
import edu.saihs.touchsense.ui.components.fullTimestamp
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.ToneColors
import edu.saihs.touchsense.ui.theme.TouchSenseTheme

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AlertDetailScreen(
    alert: Alert?,
    onBack: () -> Unit = {},
    onDelete: () -> Unit = {},
    /** Current alert levels (for "10° above the critical level"); null when unknown. */
    status: DeviceStatus? = null,
    contentPadding: PaddingValues = PaddingValues(),
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(top = 16.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back), onBack)
            Spacer(Modifier.weight(1f))
            if (alert != null) {
                CircleIconButton(Icons.Rounded.Delete, stringResource(R.string.delete_alert), onDelete, tint = MaterialTheme.colorScheme.error)
            }
        }
        if (alert == null) {
            Box(Modifier.fillMaxWidth().padding(top = 120.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
            return@Column
        }
        val tone = AppTheme.extended.severity(alert.severity)
        val sevName = stringResource(severityName(alert.severity))
        val hand = stringResource(handName(alert.side))

        // Headline: how hot it got, where, and when.
        Surface(shape = RoundedCornerShape(32.dp), color = tone.container, contentColor = tone.onContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(severityIcon(alert.severity), null, Modifier.size(20.dp), tint = tone.accent)
                    Text(
                        stringResource(R.string.severity_alert, sevName).uppercase(),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                        letterSpacing = 1.sp,
                    )
                }
                Text(
                    "${alert.maxTempC.roundToInt()}°C",
                    style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.ExtraBold, fontSize = 64.sp, lineHeight = 68.sp),
                )
                val base = status?.let { when (alert.severity) { Severity.CRITICAL -> it.criticalC; Severity.WARNING -> it.warningC; Severity.CAUTION -> it.triggerC } }
                val sentence = stringResource(R.string.peak_on, hand) +
                    (base?.takeIf { alert.maxTempC >= it }?.let { " — " + stringResource(R.string.above_level, (alert.maxTempC - it).roundToInt(), sevName.lowercase()) } ?: "")
                Text(sentence, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                Text(fullTimestamp(alert.timestampMillis, rememberDateTexts()), style = MaterialTheme.typography.bodyMedium, color = tone.onContainer.copy(alpha = 0.8f))
            }
        }

        // Heat map with a temperature legend.
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.heat_map_moment), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp))
                val frame = alert.snapshot
                if (frame != null && frame.size == FRAME_W * FRAME_H) {
                    HeatVision(frame)
                    val lo = remember(frame) { frame.minOf { it } / 100f }
                    val hi = remember(frame) { frame.maxOf { it } / 100f }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${lo.roundToInt()}°", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box(
                            Modifier.weight(1f).height(8.dp).clip(CircleShape)
                                .background(Brush.horizontalGradient((0..6).map { ironColor(it / 6f) })),
                        )
                        Text("${hi.roundToInt()}°", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    SnapshotPending()
                }
            }
        }

        // Details
        GroupCard {
            DetailRow(
                stringResource(R.string.what_vibrated),
                stringResource(when (alert.side) { Side.LEFT -> R.string.left_motor; Side.RIGHT -> R.string.right_motor; Side.BOTH -> R.string.both_motors }),
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            DetailRow(stringResource(R.string.alert_level), sevName, tone.onContainer)
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            DetailRow(
                stringResource(R.string.recorded),
                java.time.Instant.ofEpochMilli(alert.timestampMillis).atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern(stringResource(R.string.pattern_time), androidx.compose.ui.platform.LocalConfiguration.current.locales[0])),
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = valueColor)
    }
}

@Composable
private fun SnapshotPending() {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(FRAME_W / FRAME_H.toFloat())
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Icon(Icons.Rounded.WifiFind, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.snapshot_pending),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview(showSystemUi = true)
@Composable
private fun DetailPreview() = TouchSenseTheme {
    AlertDetailScreen(SampleData.alerts.first())
}

@Preview(showSystemUi = true)
@Composable
private fun DetailNoSnapshotPreview() = TouchSenseTheme {
    AlertDetailScreen(SampleData.alerts[1])
}
