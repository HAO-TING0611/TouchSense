package edu.saihs.touchsense.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/*
 * The logo's own colors, the same on every phone. A quiet ground, white cards and ink; teal is what a finger can press
 * or has switched on. All other colors mean danger, see ExtendedColors.kt.
 */
private val Ink = Color(0xFF0B2E3A)
private val DeepInk = Color(0xFF0A1F28)
private val Teal = Color(0xFF0A7580)
private val BrightTeal = Color(0xFF5CC9D3)

/*
 * The roles in this app: surface = the page, surfaceContainerLowest = cards, surfaceContainerHighest = what can be pressed
 * on either, surfaceContainer = a function that is off, surfaceBright = one that is on, primaryContainer = what is chosen.
 */
val LightColors = lightColorScheme(
    primary = Teal, onPrimary = Color.White, primaryContainer = Color(0xFFD0E9EB), onPrimaryContainer = Color(0xFF063F46),
    secondary = Ink, onSecondary = Color.White, secondaryContainer = Color(0xFFD0E9EB), onSecondaryContainer = Color(0xFF063F46),
    tertiary = Teal, onTertiary = Color.White, tertiaryContainer = Color(0xFFD0E9EB), onTertiaryContainer = Color(0xFF063F46),
    background = Color(0xFFEEF2F3), onBackground = Ink, surface = Color(0xFFEEF2F3), onSurface = Ink,
    surfaceVariant = Color(0xFFDFE7EA), onSurfaceVariant = Color(0xFF4A6470), surfaceTint = Color.White,
    surfaceBright = Color.White, surfaceDim = Color(0xFFDFE7EA), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEEF2F3),
    surfaceContainer = Color(0xFFDFE7EA), surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFDFE7EA),
    outline = Color(0xFF6F878F), outlineVariant = Color(0xFFD5DFE2),
    error = Color(0xFFC0281B), onError = Color.White, errorContainer = Color(0xFFFCE1DE), onErrorContainer = Color(0xFF5F1410),
    inverseSurface = Ink, inverseOnSurface = Color.White, inversePrimary = BrightTeal, scrim = Color.Black,
)

val DarkColors = darkColorScheme(
    primary = BrightTeal, onPrimary = Color(0xFF04222A), primaryContainer = Color(0xFF1D5560), onPrimaryContainer = Color(0xFFD8F4F6),
    secondary = Color(0xFFDCE9ED), onSecondary = DeepInk, secondaryContainer = Color(0xFF1D5560), onSecondaryContainer = Color(0xFFD8F4F6),
    tertiary = BrightTeal, onTertiary = Color(0xFF04222A), tertiaryContainer = Color(0xFF1D5560), onTertiaryContainer = Color(0xFFD8F4F6),
    background = DeepInk, onBackground = Color(0xFFF1F6F7), surface = DeepInk, onSurface = Color(0xFFF1F6F7),
    surfaceVariant = Color(0xFF234552), onSurfaceVariant = Color(0xFFA6BCC4), surfaceTint = DeepInk,
    surfaceBright = Color(0xFF214653), surfaceDim = DeepInk, surfaceContainerLowest = Color(0xFF142F3A), surfaceContainerLow = Color(0xFF0F2731),
    surfaceContainer = Color(0xFF132B35), surfaceContainerHigh = Color(0xFF1A3844), surfaceContainerHighest = Color(0xFF24444F),
    outline = Color(0xFF7F99A3), outlineVariant = Color(0xFF26454F),
    error = Color(0xFFFF8073), onError = Color(0xFF3B0600), errorContainer = Color(0xFF5C1A13), onErrorContainer = Color(0xFFFFDAD5),
    inverseSurface = Color(0xFFF1F6F7), inverseOnSurface = Ink, inversePrimary = Teal, scrim = Color.Black,
)

/** For what lies on the glove's picture or stands in its place; the same in both themes. */
object Sight {
    val ground = DeepInk
    /** Behind the picture. */
    val deep = Color(0xFF050F14)
    val raised = Color(0xFF163540)
    val on = Color.White
    val soft = Color(0xFFA6BCC4)
    val teal = BrightTeal
}
