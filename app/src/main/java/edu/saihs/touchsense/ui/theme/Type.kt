package edu.saihs.touchsense.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.R

/* Roboto Flex for letters and digits; Chinese characters come from the phone's own font. */

private val WEIGHTS = listOf(400, 500, 600, 700, 800)

@OptIn(ExperimentalTextApi::class)
private fun flex(opticalSize: Float) = FontFamily(
    WEIGHTS.map { Font(R.font.roboto_flex, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it), FontVariation.Setting("opsz", opticalSize))) },
)

/** For text. */
val Flex = flex(16f)

/** For large numbers. */
val FlexNumbers = flex(48f)

private fun text(size: Float, line: Int, weight: FontWeight, family: FontFamily = Flex) = TextStyle(
    fontFamily = family, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

val Typography = Typography(
    displayLarge = text(56f, 64, FontWeight.Bold, FlexNumbers),
    displayMedium = text(42f, 50, FontWeight.Bold, FlexNumbers),
    displaySmall = text(34f, 42, FontWeight.Bold, FlexNumbers),
    headlineLarge = text(28f, 36, FontWeight.ExtraBold),
    headlineMedium = text(26f, 34, FontWeight.ExtraBold),
    headlineSmall = text(22f, 30, FontWeight.ExtraBold),
    titleLarge = text(18f, 25, FontWeight.ExtraBold),
    titleMedium = text(17f, 23, FontWeight.Bold),
    titleSmall = text(15f, 20, FontWeight.Bold),
    bodyLarge = text(16f, 24, FontWeight.Normal),
    bodyMedium = text(15f, 21, FontWeight.Normal),
    bodySmall = text(14f, 19, FontWeight.Normal),
    labelLarge = text(15f, 20, FontWeight.Bold),
    labelMedium = text(14f, 19, FontWeight.Bold),
    labelSmall = text(12.5f, 16, FontWeight.SemiBold),
)
