package edu.saihs.touchsense.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/*
 * Touch Sense palette: three roles, nothing else.
 *  - Teal (from the logo): brand, buttons, anything active or connected.
 *  - Neutral grey: surfaces, text, anything idle or offline.
 *  - Heat (amber → orange → red): temperatures and alerts only. See ExtendedColors.
 * Secondary and tertiary reuse the teal family so Material components never add a new hue.
 */

val LightColors = lightColorScheme(
    primary = Color(0xFF00796B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEDE7),
    onPrimaryContainer = Color(0xFF00201C),
    inversePrimary = Color(0xFF7FD6C8),
    secondary = Color(0xFF4F605D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3EAE8),
    onSecondaryContainer = Color(0xFF1A2422),
    tertiary = Color(0xFF00796B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDEDE7),
    onTertiaryContainer = Color(0xFF00201C),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFCE1DE),
    onErrorContainer = Color(0xFF5F1410),
    background = Color(0xFFF6F7F7),
    onBackground = Color(0xFF1A1C1C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1C1C),
    surfaceVariant = Color(0xFFE2E5E4),
    onSurfaceVariant = Color(0xFF5A6160),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F6F5),
    surfaceContainer = Color(0xFFEEF0EF),
    surfaceContainerHigh = Color(0xFFE8EBEA),
    surfaceContainerHighest = Color(0xFFE2E5E4),
    outline = Color(0xFF8A9190),
    outlineVariant = Color(0xFFD3D8D7),
)

val DarkColors = darkColorScheme(
    primary = Color(0xFF7FD6C8),
    onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF16413B),
    onPrimaryContainer = Color(0xFFB4F0E5),
    inversePrimary = Color(0xFF00796B),
    secondary = Color(0xFFB7C4C1),
    onSecondary = Color(0xFF22302D),
    secondaryContainer = Color(0xFF2C3533),
    onSecondaryContainer = Color(0xFFD9E3E0),
    tertiary = Color(0xFF7FD6C8),
    onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF16413B),
    onTertiaryContainer = Color(0xFFB4F0E5),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF5F1410),
    errorContainer = Color(0xFF5C1A13),
    onErrorContainer = Color(0xFFFFDAD5),
    background = Color(0xFF111413),
    onBackground = Color(0xFFE1E3E2),
    surface = Color(0xFF111413),
    onSurface = Color(0xFFE1E3E2),
    surfaceVariant = Color(0xFF3A403F),
    onSurfaceVariant = Color(0xFFB4BBB9),
    surfaceContainerLowest = Color(0xFF0B0E0D),
    surfaceContainerLow = Color(0xFF191C1B),
    surfaceContainer = Color(0xFF1D2120),
    surfaceContainerHigh = Color(0xFF272B2A),
    surfaceContainerHighest = Color(0xFF323635),
    outline = Color(0xFF858C8A),
    outlineVariant = Color(0xFF3A403F),
)
