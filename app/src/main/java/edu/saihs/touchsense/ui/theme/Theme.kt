package edu.saihs.touchsense.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val TouchSenseShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/**
 * Material 3 Expressive theme. By default the colors follow the phone's
 * wallpaper (Material You dynamic color, always available since minSdk is 36).
 * Pass `dynamicColor = false` (e.g. in previews) for the fixed TouchSense teal.
 * The heat ramp (caution / warning / critical) never changes with the wallpaper.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TouchSenseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
        dynamicColor -> dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    val baseExtended = if (darkTheme) DarkExtendedColors else LightExtendedColors
    val extended = remember(colorScheme, baseExtended, dynamicColor) {
        if (dynamicColor) baseExtended.followScheme(colorScheme) else baseExtended
    }
    CompositionLocalProvider(LocalExtendedColors provides extended) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            typography = Typography,
            shapes = TouchSenseShapes,
            content = content,
        )
    }
}

/** Shortcut: `AppTheme.extended.critical` etc. */
object AppTheme {
    val extended: ExtendedColors
        @Composable get() = LocalExtendedColors.current
    val colors
        @Composable get() = MaterialTheme.colorScheme
}
