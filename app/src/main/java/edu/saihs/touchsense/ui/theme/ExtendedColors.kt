package edu.saihs.touchsense.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import edu.saihs.touchsense.model.Severity

/** A container color with its content color and an accent (icon badge, dot, line). */
@Immutable
data class ToneColors(val container: Color, val onContainer: Color, val accent: Color)

/**
 * Colors outside the Material scheme. Kept deliberately small:
 * [active] / [inactive] for every status (Bluetooth, Wi-Fi, battery, motors),
 * and the heat ramp [caution] → [warning] → [critical] for temperatures and alerts only.
 */
@Immutable
data class ExtendedColors(
    val active: ToneColors,
    val inactive: ToneColors,
    val caution: ToneColors,
    val warning: ToneColors,
    val critical: ToneColors,
) {
    fun severity(s: Severity) = when (s) {
        Severity.CRITICAL -> critical
        Severity.WARNING -> warning
        Severity.CAUTION -> caution
    }
}

val LightExtendedColors = ExtendedColors(
    active = ToneColors(Color(0xFFCDEDE7), Color(0xFF00201C), Color(0xFF00897B)),
    inactive = ToneColors(Color(0xFFEEF0EF), Color(0xFF4A5250), Color(0xFFA3ABA9)),
    caution = ToneColors(Color(0xFFFFF1CF), Color(0xFF5C4300), Color(0xFFE0A800)),
    warning = ToneColors(Color(0xFFFFE2CC), Color(0xFF6B3300), Color(0xFFEF7A1A)),
    critical = ToneColors(Color(0xFFFCE1DE), Color(0xFF5F1410), Color(0xFFD9382A)),
)

val DarkExtendedColors = ExtendedColors(
    active = ToneColors(Color(0xFF16413B), Color(0xFFB4F0E5), Color(0xFF4DB6AC)),
    inactive = ToneColors(Color(0xFF272B2A), Color(0xFFC4CCCA), Color(0xFF6F7876)),
    caution = ToneColors(Color(0xFF453700), Color(0xFFFBE7A0), Color(0xFFE5C04A)),
    warning = ToneColors(Color(0xFF4F2A06), Color(0xFFFFDCC0), Color(0xFFF0A060)),
    critical = ToneColors(Color(0xFF5C1A13), Color(0xFFFFDAD5), Color(0xFFFF8A80)),
)

/**
 * Status colors taken from the (dynamic) Material scheme so they match the
 * wallpaper; the heat ramp keeps its fixed, meaningful colors.
 */
fun ExtendedColors.followScheme(scheme: ColorScheme) = copy(
    active = ToneColors(scheme.primaryContainer, scheme.onPrimaryContainer, scheme.primary),
    inactive = ToneColors(scheme.surfaceContainerHigh, scheme.onSurfaceVariant, scheme.outline),
)

val LocalExtendedColors = staticCompositionLocalOf { LightExtendedColors }
