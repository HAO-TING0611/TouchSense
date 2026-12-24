package edu.saihs.touchsense.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp

/**
 * How round something is tells what it is for. The larger the corner, the more important the card; only what a finger
 * presses is round from end to end.
 */
object Round {
    /** The one card of a page that matters most. */
    val main = RoundedCornerShape(28.dp)
    /** Everything beside it: lists, notes, settings. */
    val info = RoundedCornerShape(16.dp)
    /** Words and signs on a picture. */
    val label = RoundedCornerShape(8.dp)
    val press = CircleShape
}

private val TouchSenseShapes = Shapes(
    extraSmall = Round.label, small = Round.label, medium = Round.info, large = Round.info, extraLarge = Round.main,
)

/** The app's own colors, letters and shapes; they don't follow the phone's wallpaper. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TouchSenseTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExtendedColors provides if (darkTheme) DarkExtendedColors else LightExtendedColors) {
        MaterialExpressiveTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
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
}
