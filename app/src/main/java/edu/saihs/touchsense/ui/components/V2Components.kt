package edu.saihs.touchsense.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import edu.saihs.touchsense.ui.theme.AppTheme
import kotlin.math.roundToInt

// ---------------------------------------------------------------- Severity helpers

fun severityIcon(s: Severity): ImageVector = when (s) {
    Severity.CRITICAL -> Icons.Rounded.LocalFireDepartment
    Severity.WARNING -> Icons.Rounded.Warning
    Severity.CAUTION -> Icons.Rounded.Thermostat
}

@StringRes
fun severityName(s: Severity) = when (s) {
    Severity.CRITICAL -> R.string.sev_critical
    Severity.WARNING -> R.string.sev_warning
    Severity.CAUTION -> R.string.sev_caution
}

@StringRes
fun handName(side: Side) = when (side) {
    Side.LEFT -> R.string.hand_left
    Side.RIGHT -> R.string.hand_right
    Side.BOTH -> R.string.hand_both
}

/** Round badge with the severity icon: shape and color both tell the level. */
@Composable
fun SeverityBadge(severity: Severity, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val tone = AppTheme.extended.severity(severity)
    Box(modifier.size(size).clip(CircleShape).background(tone.container), contentAlignment = Alignment.Center) {
        Icon(severityIcon(severity), null, Modifier.size(size * 0.5f), tint = tone.accent)
    }
}

/** "Critical · left hand", time underneath, peak temperature on the right. */
@Composable
fun AlertRow(alert: Alert, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tone = AppTheme.extended.severity(alert.severity)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SeverityBadge(alert.severity)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.alert_title, stringResource(severityName(alert.severity)), stringResource(handName(alert.side))),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    shortTimestamp(alert.timestampMillis, rememberDateTexts()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "${alert.maxTempC.roundToInt()}°",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                color = tone.onContainer,
            )
        }
    }
}

// ---------------------------------------------------------------- Layout pieces

/** 44 dp round icon button used in page headers. */
@Composable
fun CircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.size(44.dp).semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = tint) }
    }
}

/** Small uppercase label above a group ("ALERTS", "YESTERDAY"). */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
        letterSpacing = 1.2.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
    )
}

/** White rounded card holding a group of rows. */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) { Column(Modifier.padding(vertical = 4.dp), content = content) }
}

/** Icon in a circle, title, current value, chevron. */
@Composable
fun SettingsRow(icon: ImageVector, title: String, value: String?, onClick: () -> Unit, enabled: Boolean = true) {
    Surface(onClick = onClick, enabled = enabled, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (value != null) {
                Text(
                    value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------- Heat scale

/** Lowest and highest temperatures drawn on a heat scale. */
fun scaleRange(critical: Float): ClosedFloatingPointRange<Float> = 20f..maxOf(critical + 20f, 60f)

/**
 * Safe → caution → warning → critical gradient with a tick at each level and,
 * when [value] is given, a round marker at the current temperature.
 */
@Composable
fun HeatScale(
    value: Float?,
    caution: Float,
    warning: Float,
    critical: Float,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
) {
    val ext = AppTheme.extended
    val range = scaleRange(critical)
    fun frac(t: Float) = ((t - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    val marker by animateFloatAsState(frac(value ?: range.start), MaterialTheme.motionScheme.slowSpatialSpec(), label = "marker")
    val safe = MaterialTheme.colorScheme.primary
    val markerFill = MaterialTheme.colorScheme.surfaceContainerLowest
    val onSurface = MaterialTheme.colorScheme.onSurface
    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
            val barH = 10.dp.toPx()
            val top = (size.height - barH) / 2
            val c = frac(caution); val w = frac(warning); val k = frac(critical)
            drawRoundRect(
                Brush.horizontalGradient(
                    0f to safe, c to safe, c to ext.caution.accent, w to ext.warning.accent, k to ext.critical.accent, 1f to ext.critical.accent,
                ),
                topLeft = androidx.compose.ui.geometry.Offset(0f, top),
                size = androidx.compose.ui.geometry.Size(size.width, barH),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2),
            )
            for (f in listOf(c, w, k)) {
                drawRect(markerFill, topLeft = androidx.compose.ui.geometry.Offset(size.width * f - 1.dp.toPx(), top), size = androidx.compose.ui.geometry.Size(2.dp.toPx(), barH))
            }
            if (value != null) {
                val cx = (size.width * marker).coerceIn(size.height / 2, size.width - size.height / 2)
                val r = size.height / 2 - 1.dp.toPx()
                drawCircle(markerFill, r, androidx.compose.ui.geometry.Offset(cx, size.height / 2))
                drawCircle(onSurface, r, androidx.compose.ui.geometry.Offset(cx, size.height / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
            }
        }
        if (showLabels) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(18.dp)) {
                for (t in listOf(caution, warning, critical)) {
                    Text(
                        "${t.roundToInt()}°",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.offset(x = maxWidth * frac(t) - 10.dp).width(24.dp),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Floating toolbar

enum class MainTab(val icon: ImageVector, @param:StringRes val label: Int) {
    HOME(Icons.Rounded.Home, R.string.nav_home),
    ALERTS(Icons.Rounded.Notifications, R.string.nav_alerts),
    DEVICE(Icons.Rounded.Sensors, R.string.nav_device),
}

/**
 * Floating toolbar (Material 3 expressive, vibrant): icon buttons on a
 * primary-container pill; the current page is a wider filled pill.
 */
@Composable
fun FloatingNavToolbar(selected: MainTab, alertBadge: Int, onSelect: (MainTab) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .shadow(12.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(CircleShape)
            .background(colors.primaryContainer)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MainTab.entries.forEach { tab ->
            val on = tab == selected
            val width by animateDpAsState(if (on) 64.dp else 48.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "w")
            val bg by animateColorAsState(if (on) colors.primary else Color.Transparent, label = "bg")
            val fg by animateColorAsState(if (on) colors.onPrimary else colors.onPrimaryContainer, label = "fg")
            val label = stringResource(tab.label)
            Surface(
                onClick = { onSelect(tab) },
                shape = CircleShape,
                color = bg,
                modifier = Modifier
                    .width(width)
                    .height(48.dp)
                    .semantics { contentDescription = label; this.selected = on; role = Role.Tab },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (tab == MainTab.ALERTS && alertBadge > 0) {
                        BadgedBox(badge = { Badge(containerColor = AppTheme.extended.critical.accent, contentColor = Color.White) { Text("$alertBadge") } }) {
                            Icon(tab.icon, null, tint = fg)
                        }
                    } else {
                        Icon(tab.icon, null, tint = fg)
                    }
                }
            }
        }
    }
}

/** Big page title with an optional subtitle and trailing action. */
@Composable
fun PageHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.ExtraBold))
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

fun Modifier.outlined(color: Color, width: Dp = 1.5.dp, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(28.dp)) =
    this.border(width, color, shape)
