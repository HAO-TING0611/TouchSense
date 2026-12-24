package edu.saihs.touchsense.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import edu.saihs.touchsense.model.Severity

/**
 * One kind of danger. [solid] with [onSolid] on it: the glove is warning about it now. [accent]: lines and marks on a
 * picture. On the page's own ground: [text] for its name, [line] for small drawings.
 */
@Immutable
data class ToneColors(val container: Color, val onContainer: Color, val accent: Color, val solid: Color, val onSolid: Color, val text: Color, val line: Color)

/** The colors of danger, from warm to "don't touch", and of cold and sharp things. Nothing else in the app is colored like them. */
@Immutable
data class ExtendedColors(val caution: ToneColors, val warning: ToneColors, val critical: ToneColors, val cold: ToneColors, val sharp: ToneColors) {
    fun severity(s: Severity) = when (s) {
        Severity.CRITICAL -> critical
        Severity.WARNING -> warning
        Severity.CAUTION -> caution
        Severity.COLD -> cold
        Severity.SHARP -> sharp
    }
}

/** For the light theme, and for everything that is drawn on a picture. */
val LightExtendedColors = ExtendedColors(
    caution = ToneColors(Color(0xFFFFF1CF), Color(0xFF5C4300), Color(0xFFE0A800), Color(0xFFF2C230), Color(0xFF2E2200), Color(0xFF7A5900), Color(0xFFB98500)),
    warning = ToneColors(Color(0xFFFFE2CC), Color(0xFF6B3300), Color(0xFFEF7A1A), Color(0xFFEF7A1A), Color(0xFF2B1400), Color(0xFFAD4B00), Color(0xFFD96A0B)),
    critical = ToneColors(Color(0xFFFCE1DE), Color(0xFF5F1410), Color(0xFFD9382A), Color(0xFFC9291C), Color.White, Color(0xFFC0281B), Color(0xFFD9382A)),
    cold = ToneColors(Color(0xFFD8ECFC), Color(0xFF0A3352), Color(0xFF2478B8), Color(0xFF1F6CA8), Color.White, Color(0xFF1F6CA8), Color(0xFF2478B8)),
    sharp = ToneColors(Color(0xFFF1E2FB), Color(0xFF3F1960), Color(0xFF8A45BF), Color(0xFF7B35B5), Color.White, Color(0xFF7B35B5), Color(0xFF8A45BF)),
)

val DarkExtendedColors = LightExtendedColors.run {
    copy(
        caution = caution.copy(container = Color(0xFF453700), onContainer = Color(0xFFFBE7A0), text = Color(0xFFF2C230), line = Color(0xFFF2C230)),
        warning = warning.copy(container = Color(0xFF4F2A06), onContainer = Color(0xFFFFDCC0), text = Color(0xFFFF9A45), line = Color(0xFFFF9A45)),
        critical = critical.copy(container = Color(0xFF5C1A13), onContainer = Color(0xFFFFDAD5), text = Color(0xFFFF8073), line = Color(0xFFFF8073)),
        cold = cold.copy(container = Color(0xFF123750), onContainer = Color(0xFFCBE6FB), text = Color(0xFF7ABAEB), line = Color(0xFF7ABAEB)),
        sharp = sharp.copy(container = Color(0xFF44245E), onContainer = Color(0xFFF0DCFF), text = Color(0xFFCF9BFF), line = Color(0xFFCF9BFF)),
    )
}

val LocalExtendedColors = staticCompositionLocalOf { LightExtendedColors }
