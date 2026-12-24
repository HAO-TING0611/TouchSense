package edu.saihs.touchsense.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Severity

/** The app's own signs on a 24x24 grid, drawn with the same round pen as the logo and the drawing of the glove. */
object Signs {
    private fun sign(lines: String, areas: String? = null, pen: Float = 2.1f) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        val ink = SolidColor(Color.Black)
        addPath(addPathNodes(lines), stroke = ink, strokeLineWidth = pen, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        if (areas != null) addPath(addPathNodes(areas), fill = ink)
    }.build()

    /** The glove sees: pictures keep coming. */
    val eyeOpen = sign("M1.6,12C4.8,6.8 8.2,4.8 12,4.8S19.2,6.8 22.4,12C19.2,17.2 15.8,19.2 12,19.2S4.8,17.2 1.6,12Z", "M12,8.4a3.6,3.6 0 1,0 0,7.2a3.6,3.6 0 1,0 0,-7.2Z")
    /** It has seen something, but not just now. */
    val eyeHalf = sign("M1.6,11H22.4C19.2,16.2 15.8,18.2 12,18.2S4.8,16.2 1.6,11Z", "M8.2,11a3.8,3.8 0 0,0 7.6,0Z")
    /** It sees nothing. */
    val eyeClosed = sign("M1.6,10C4.8,15.2 8.2,17.2 12,17.2S19.2,15.2 22.4,10M5.4,14.6L3.4,17.6M12,17.4V21M18.6,14.6L20.6,17.6")

    val temperature = sign("M9.2,4.6a2.8,2.8 0 0,1 5.6,0V13.2a4.8,4.8 0 1,1 -5.6,0ZM12,9V16.4")
    val grasp = sign(
        "M3.4,8V5.4a2,2 0 0,1 2,-2H8M16,3.4h2.6a2,2 0 0,1 2,2V8M20.6,16v2.6a2,2 0 0,1 -2,2H16M8,20.6H5.4a2,2 0 0,1 -2,-2V16",
        "M12,8.8a3.2,3.2 0 1,0 0,6.4a3.2,3.2 0 1,0 0,-6.4Z",
    )
    val sharp = sign("M9,9.2L20.6,20.4M9,14.8L20.6,3.6M6.4,3.6a3.1,3.1 0 1,0 0,6.2a3.1,3.1 0 1,0 0,-6.2ZM6.4,14.2a3.1,3.1 0 1,0 0,6.2a3.1,3.1 0 1,0 0,-6.2Z")

    private const val WAVE = "c-3.6,3 3.6,6 0,9s3.6,6 0,9"
    /** Heat: the more waves, the hotter. Nobody has to tell the colors apart. */
    val warm = sign("M12,3$WAVE")
    val hot = sign("M8,3${WAVE}M16,3$WAVE")
    val dontTouch = sign("M5,3${WAVE}M12,3${WAVE}M19,3$WAVE")
    val cold = sign("M12,2.4V21.6M3.8,7.2L20.2,16.8M20.2,7.2L3.8,16.8")

    val bell = sign("M6,16.6V10.6a6,6 0 0,1 12,0V16.6L19.6,18.6H4.4ZM10,21.4h4")
    val hand = sign(
        "M7,12.6V6.9a1.55,1.55 0 0,1 3.1,0V11M10.1,11V4.5a1.55,1.55 0 0,1 3.1,0V11M13.2,11V5.6a1.55,1.55 0 0,1 3.1,0V11.8" +
            "M16.3,11.8V8.4a1.55,1.55 0 0,1 3.1,0V14.6c0,4.3 -2.5,6.9 -6.4,6.9c-3,0 -4.8,-1.3 -6.2,-3.8L4.4,13.8a1.6,1.6 0 0,1 2.6,-1.8",
    )
    val vibration = sign("M9.4,4h5.2a1.4,1.4 0 0,1 1.4,1.4V18.6a1.4,1.4 0 0,1 -1.4,1.4H9.4A1.4,1.4 0 0,1 8,18.6V5.4A1.4,1.4 0 0,1 9.4,4ZM4.4,8v8M19.6,8v8M1.2,10.4v3.2M22.8,10.4v3.2")
    val ruler = sign("M3.8,8h16.4a1.4,1.4 0 0,1 1.4,1.4v5.2a1.4,1.4 0 0,1 -1.4,1.4H3.8a1.4,1.4 0 0,1 -1.4,-1.4V9.4A1.4,1.4 0 0,1 3.8,8ZM7,8.4v2.8M11,8.4v4M15,8.4v2.8")
    val wifi = sign("M2.4,9.4a14,14 0 0,1 19.2,0M6,13.4a8.8,8.8 0 0,1 12,0", "M12,15.8a1.9,1.9 0 1,0 0,3.8a1.9,1.9 0 1,0 0,-3.8Z")
    val clock = sign("M12,2.8a9.2,9.2 0 1,0 0,18.4a9.2,9.2 0 1,0 0,-18.4ZM12,7.2V12.4L15.6,14.6")
    /** The small screen on the glove. */
    val display = sign("M4,5.6H20a1.8,1.8 0 0,1 1.8,1.8v9.2a1.8,1.8 0 0,1 -1.8,1.8H4a1.8,1.8 0 0,1 -1.8,-1.8V7.4A1.8,1.8 0 0,1 4,5.6ZM6.4,10h4.4M6.4,14h7.6")
    val globe = sign("M12,2.6a9.4,9.4 0 1,0 0,18.8a9.4,9.4 0 1,0 0,-18.8ZM2.8,12H21.2M12,2.8c4.8,5.2 4.8,13.2 0,18.4c-4.8,-5.2 -4.8,-13.2 0,-18.4")
    val code = sign("M8,6L2.4,12L8,18M16,6L21.6,12L16,18")
    val unlink = sign("M9.4,14.6L14.6,9.4M10.6,6.8L13,4.4a4.6,4.6 0 0,1 6.6,6.6L17.2,13.4M13.4,17.2L11,19.6a4.6,4.6 0 0,1 -6.6,-6.6L6.8,10.6M3.4,3.4L20.6,20.6")
    val chart = sign("M2.8,13.4L7.6,8.6L12,15L16.4,5.4L21.2,11.4")
    val check = sign("M4.4,12.6L9.6,17.8L19.8,6.4")
    val back = sign("M10.6,5L3.6,12L10.6,19M4,12H20.4")
    val forward = sign("M9,5L16,12L9,19", pen = 2.4f)
    val close = sign("M5,5L19,19M19,5L5,19")
    val delete = sign("M4,6.4H20M9,6.2V4.2a1.4,1.4 0 0,1 1.4,-1.4h3.2A1.4,1.4 0 0,1 15,4.2V6.2M6,6.6L6.9,19.4a1.8,1.8 0 0,0 1.8,1.6h6.6a1.8,1.8 0 0,0 1.8,-1.6L18,6.6M10.2,10.4V16.8M13.8,10.4V16.8")
    val enlarge = sign("M14,3.6H20.4V10M10,20.4H3.6V14M20,4L14,10M4,20L10,14")
    val pause = sign("M8.4,5V19M15.6,5V19", pen = 3f)
    val play = sign("M7.4,4.8V19.2L19,12Z")
    val plus = sign("M12,5V19M5,12H19", pen = 2.4f)
    val minus = sign("M5,12H19", pen = 2.4f)
    val swipeUp = sign("M5,15.4L12,8.4L19,15.4", pen = 2.4f)
    val up = sign("M12,20.4V4M5,10.6L12,3.6L19,10.6")
    val down = sign("M12,3.6V20M5,13.4L12,20.4L19,13.4")
    val left = back
    val right = sign("M13.4,5L20.4,12L13.4,19M20,12H3.6")
}

fun severityIcon(s: Severity): ImageVector = when (s) {
    Severity.CAUTION -> Signs.warm
    Severity.WARNING -> Signs.hot
    Severity.CRITICAL -> Signs.dontTouch
    Severity.COLD -> Signs.cold
    Severity.SHARP -> Signs.sharp
}

fun functionIcon(f: GloveFunction): ImageVector = when (f) {
    GloveFunction.TEMPERATURE -> Signs.temperature
    GloveFunction.GRASP -> Signs.grasp
    GloveFunction.SHARP -> Signs.sharp
}
