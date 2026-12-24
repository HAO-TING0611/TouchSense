package edu.saihs.touchsense.ui.glove

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.components.FlatHand
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.theme.Round

/**
 * The glove on the hand, seen by the one who wears it. Its motors shine through the case, and each one is a switch.
 * [enabled]: the ones that are on (Motor masks); the last one can't be switched off. Around those that are [running] there are waves.
 */
@Composable
fun MotorSwitches(enabled: Int, canChange: Boolean, running: Set<Motor>, onChange: (Motor, Boolean) -> Unit, modifier: Modifier = Modifier) {
    val loaded = rememberGloveModel()
    var failed by remember { mutableStateOf(false) }
    val model = loaded?.getOrNull()?.takeIf { !failed }
    val on = Motor.entries.filter { enabled and it.mask != 0 }
    BoxWithConstraints(modifier.fillMaxWidth().height(WORN_HEIGHT)) {
        if (loaded == null) return@BoxWithConstraints
        val c = MaterialTheme.colorScheme
        val density = LocalDensity.current
        val size = with(density) { Offset(maxWidth.toPx(), maxHeight.toPx()) }
        val places: Map<Motor, Offset>
        if (model != null) {
            // A colored sign on the lid would look like a fifth switch.
            val colors = modelColors(canChange).let { it.copy(tone = it.ground, toneShade = it.shade) }
            val busy = if (canChange) on.flatMapTo(HashSet()) { it.pieces } else emptySet()
            ModelView(model, { ModelScene(FROM_THE_ARM, colors, density.density, lifted = mapOf(Part.MOTORS to 1f), dim = 0.45f, busy = busy) }, { failed = true }, Modifier.fillMaxSize())
            val camera = remember(size) { ModelCamera(FROM_THE_ARM, size.x, size.y) }
            MotorWaves(model, running, { camera }, { 0f }, Modifier.fillMaxSize())
            places = remember(model, camera) { model.motorsOn(camera) }
        } else places = FlatHand(if (canChange) on else emptyList(), size)
        for ((motor, at) in places) {
            val isOn = motor in on
            val name = stringResource(motor.labelRes)
            Box(
                Modifier.offset { (at - Offset(SWITCH.toPx(), SWITCH.toPx()) / 2f).round() }.size(SWITCH).clip(Round.press)
                    .toggleable(isOn, enabled = canChange && enabled != motor.mask, role = Role.Switch) { onChange(motor, it) }
                    .semantics { contentDescription = name },
                Alignment.Center,
            ) {
                // The lines of the motor would run through the sign.
                val filled = isOn && canChange
                Box(Modifier.size(24.dp).background(if (filled) c.primary else if (model != null) c.surfaceContainerLowest else c.surfaceContainerHighest, Round.press), Alignment.Center) {
                    Icon(if (isOn) Signs.check else Signs.close, null, Modifier.size(18.dp), tint = if (filled) c.onPrimary else if (canChange) c.onSurface else c.onSurfaceVariant)
                }
            }
        }
    }
}

/** Where on the view the motors are. */
fun GloveModel.motorsOn(camera: ModelCamera): Map<Motor, Offset> =
    Motor.entries.associateWith { m -> camera.place(pieces.first { it.id == m.pieces.last() }.middle) }

val WORN_HEIGHT = 264.dp
/** A finger needs this much. */
val SWITCH = 48.dp
