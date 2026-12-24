package edu.saihs.touchsense.ui.glove

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.components.BatterySign
import edu.saihs.touchsense.ui.components.GloveDrawing
import edu.saihs.touchsense.ui.components.HandMap
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.MainButton
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.NoteRow
import edu.saihs.touchsense.ui.components.PartLook
import edu.saihs.touchsense.ui.components.SIGN_WIDTH
import edu.saihs.touchsense.ui.components.SensorHeadSign
import edu.saihs.touchsense.ui.components.SignalSign
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.isWide
import edu.saihs.touchsense.ui.components.rememberBeat
import kotlinx.coroutines.delay

/** Why there is no link, or what helps. What was known just before it broke tells a weak signal from an empty battery. */
@StringRes
fun whyOffline(g: GloveState): Int {
    val last = g.last
    return when {
        g.problem != null && (g.problem != LinkProblem.HOTSPOT_NOT_JOINED || last == null) -> g.problem.textRes
        last == null -> R.string.offline_body
        (last.batteryPercent ?: 100) < NEARLY_EMPTY -> R.string.lost_battery
        last.signal == null -> R.string.offline_body
        last.signal.weak -> R.string.lost_weak
        else -> R.string.lost_fine
    }
}

/** The glove switches itself off soon after this. */
private const val NEARLY_EMPTY = 8

/** What does not work, where on the glove, and what the hand has to do without. */
@Composable
fun FaultNote(fault: Fault, onClick: (() -> Unit)?) = NoteRow(stringResource(fault.title), stringResource(fault.text), onClick) {
    when (fault) {
        Fault.NO_SENSOR_BOARD -> SensorHeadSign({ PartLook.UNKNOWN })
        Fault.WEAK_SIGNAL -> Beside { SignalSign(1, Modifier.size(31.dp, 23.dp)) }
        Fault.TOO_SLOW, Fault.TOO_DARK -> Beside { Icon(Signs.eyeHalf, null, Modifier.size(32.dp)) }
        Fault.NO_RECOGNITION -> Beside { Icon(Signs.eyeClosed, null, Modifier.size(32.dp)) }
        Fault.NO_FUEL_GAUGE -> Beside { BatterySign(0, false, Modifier.size(38.dp, 21.dp)) }
        Fault.NO_DISPLAY -> Beside { Icon(Signs.display, null, Modifier.size(30.dp)) }
        else -> SensorHeadSign({ if (it != fault.part) PartLook.FINE else if (fault.broken) PartLook.BROKEN else PartLook.RESTING })
    }
}

/** The link broke a moment ago. */
@Composable
fun BreakNote(g: GloveState) = NoteRow(stringResource(R.string.link_break), stringResource(whyOffline(g))) { Beside { SignalSign(0, Modifier.size(31.dp, 23.dp)) } }

/** As wide as the drawing of the sensors, so that the texts of several notes begin below each other. */
@Composable
fun Beside(sign: @Composable () -> Unit) = Box(Modifier.width(SIGN_WIDTH), Alignment.Center) { sign() }

/** The most important thing that is wrong now, if there is one, in a card of its own. */
@Composable
fun Trouble(g: GloveState, video: GloveVideo<*>, onClick: (() -> Unit)?) {
    if (g.pausing) InfoCard { BreakNote(g) }
    else faultsOf(g, video).firstOrNull()?.let { InfoCard { FaultNote(it, onClick) } }
}

/** At the end of the main card while the glove warns: what the hand feels, so that one learns to tell it without looking. */
@Composable
fun FeltLine(g: GloveState, h: Headline) {
    val s = g.status ?: return
    val felt = feltNow(g, h) ?: return
    if (felt.buzz.isEmpty()) return
    val (word, why) = told(felt, g, s.motorCount)
    Row(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 16.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        HandMap(felt.buzz, rememberBeat(felt.buzz), s.motors)
        Text(if (why == null) word else stringResource(R.string.word_means, word, why), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
    }
}

/** No link: the glove without life in it, why, and the one thing to do about it. */
@Composable
fun OfflineCard(g: GloveState, onReconnect: () -> Unit) {
    val searching = g.connection == ConnectionState.Connecting
    MainCard {
        QuietGlove(Modifier.fillMaxWidth().height(if (isWide()) 150.dp else 230.dp), searching = searching, motors = Motor.fitted(g.motors))
        Column(Modifier.fillMaxWidth().padding(start = 22.dp, top = 8.dp, end = 22.dp, bottom = 22.dp), Arrangement.spacedBy(4.dp)) {
            Text(stringResource(if (searching) R.string.searching_title else R.string.offline_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(if (searching) R.string.searching_body else whyOffline(g)), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!searching) MainButton(stringResource(R.string.reconnect), onReconnect, Modifier.padding(top = 14.dp))
        }
    }
}

/** The glove as a picture: pale while nobody hears from it. While the phone is [searching] for it, its parts light up in turn. */
@Composable
fun QuietGlove(modifier: Modifier = Modifier, alive: Boolean = false, searching: Boolean = false, motors: Int = Motor.SIX) {
    val loaded = rememberGloveModel()
    var failed by remember { mutableStateOf(false) }
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(searching) { step = 0; while (searching) { delay(650); step++ } }
    val lit = if (step == 0) null else CHOICES[(step - 1) % CHOICES.size]
    val model = loaded?.getOrNull()
    Box(modifier, Alignment.Center) {
        if (model != null && !failed) {
            val colors = modelColors(alive).let { if (searching) it.copy(tone = MaterialTheme.colorScheme.primaryContainer) else it }
            val density = LocalDensity.current.density
            ModelView(model, { ModelScene(WHOLE_GLOVE, colors, density, lifted = lit?.let { mapOf(it to 1f) }.orEmpty()) }, { failed = true }, Modifier.fillMaxSize())
        } else if (loaded != null) GloveDrawing({ if (alive || it == lit) PartLook.FINE else PartLook.UNKNOWN }, battery = null, motors)
    }
}
