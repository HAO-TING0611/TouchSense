package edu.saihs.touchsense.ui.device

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.SavedDevice
import edu.saihs.touchsense.link.Signal
import edu.saihs.touchsense.model.Buzz
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.SharpState
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.ChoicePill
import edu.saihs.touchsense.ui.components.EvenRows
import edu.saihs.touchsense.ui.components.GloveDrawing
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.InfoRow
import edu.saihs.touchsense.ui.components.LinkSigns
import edu.saihs.touchsense.ui.components.MainButton
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.PageName
import edu.saihs.touchsense.ui.components.PartLook
import edu.saihs.touchsense.ui.components.PlainIconButton
import edu.saihs.touchsense.ui.components.SettingRow
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TopLine
import edu.saihs.touchsense.ui.components.WHOLE
import edu.saihs.touchsense.ui.components.isWide
import edu.saihs.touchsense.ui.components.rememberBeat
import edu.saihs.touchsense.ui.components.signalName
import edu.saihs.touchsense.ui.glove.CHOICES
import edu.saihs.touchsense.ui.glove.Fault
import edu.saihs.touchsense.ui.glove.FaultNote
import edu.saihs.touchsense.ui.glove.GloveState
import edu.saihs.touchsense.ui.glove.GloveViewer
import edu.saihs.touchsense.ui.glove.Note
import edu.saihs.touchsense.ui.glove.Part
import edu.saihs.touchsense.ui.glove.faultsOf
import edu.saihs.touchsense.ui.glove.feltNow
import edu.saihs.touchsense.ui.glove.gloveState
import edu.saihs.touchsense.ui.glove.headline
import edu.saihs.touchsense.ui.glove.pieces
import edu.saihs.touchsense.ui.glove.rememberGloveModel
import edu.saihs.touchsense.ui.glove.whereNearest
import edu.saihs.touchsense.ui.glove.whyOffline
import edu.saihs.touchsense.ui.settings.SettingsSheet
import edu.saihs.touchsense.ui.settings.connectedThrough
import edu.saihs.touchsense.ui.settings.currentLanguageLabel
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class GlovePageViewModel(repo: DeviceRepository) : ViewModel() {
    val state: StateFlow<GloveState> = repo.gloveState().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GloveState())
    val signal: StateFlow<Signal?> = repo.signal
}

/** The glove itself: a model whose parts tell how they are, and what can be set. */
@Composable
fun DeviceScreen(
    g: GloveState,
    signal: Signal?,
    device: SavedDevice?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenLevels: () -> Unit,
    onOpenSheet: (SettingsSheet) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var chosen by rememberSaveable { mutableStateOf<Part?>(null) }
    BackHandler(chosen != null) { chosen = null }
    val faults = faultsOf(g)
    // The one that takes the place of "All parts are fine": best one that the model can point at.
    val told = faults.filter { it.onModel }.let { all -> all.firstOrNull { it.broken } ?: all.firstOrNull() } ?: faults.firstOrNull { it.broken && it.part != null }
    val s = g.status.takeIf { g.connected }
    CardPage(
        contentPadding,
        top = {
            TopLine {
                PageName(stringResource(R.string.nav_device), large = true)
                LinkSigns(g, Modifier.padding(end = 12.dp))
            }
        },
        main = {
            MainCard {
                GloveModelCard(g, signal, faults, told, chosen) { chosen = it }
                if (!g.connected && device != null && g.connection != ConnectionState.Connecting) {
                    MainButton(stringResource(R.string.reconnect), onConnect, Modifier.padding(start = 22.dp, bottom = 20.dp))
                }
            }
            val others = faults - setOfNotNull(told)
            if (others.isNotEmpty()) InfoCard { others.forEach { f -> FaultNote(f, if (f.onModel) ({ chosen = f.part }) else null) } }
        },
        more = {
            InfoCard {
                SettingRow(Signs.temperature, stringResource(R.string.set_levels), s?.let { stringResource(R.string.from_c, it.triggerC.roundToInt()) }, onOpenLevels)
                SettingRow(Signs.vibration, stringResource(R.string.set_vibration), s?.let { stringResource(R.string.strength_value, it.strengthPercent) }) { onOpenSheet(SettingsSheet.VIBRATION) }
                SettingRow(Signs.ruler, stringResource(R.string.set_grasp), s?.let { stringResource(R.string.value_cm, it.nearCm) }) { onOpenSheet(SettingsSheet.GRASP) }
            }
            InfoCard {
                SettingRow(Signs.wifi, stringResource(R.string.set_link), connectedThrough(device)) { onOpenSheet(SettingsSheet.WIFI) }
                SettingRow(Signs.globe, stringResource(R.string.language), currentLanguageLabel()) { onOpenSheet(SettingsSheet.LANGUAGE) }
                SettingRow(Signs.code, stringResource(R.string.developer), null) { onOpenSheet(SettingsSheet.DEVELOPER) }
            }
            if (device != null) InfoCard {
                InfoRow(onClick = onDisconnect) {
                    Icon(Signs.unlink, null, Modifier.size(22.dp))
                    Text(stringResource(R.string.disconnect), style = MaterialTheme.typography.titleMedium)
                }
            }
        },
    )
}

/** Whether the model has the part. */
private val Fault.onModel: Boolean get() = part?.pieces?.isNotEmpty() == true

// ---------------------------------------------------------------- The model and what is written on it

@Composable
private fun GloveModelCard(g: GloveState, signal: Signal?, faults: List<Fault>, told: Fault?, chosen: Part?, onChoose: (Part?) -> Unit) {
    val loaded = rememberGloveModel()
    var failed by remember { mutableStateOf(false) }
    val model = loaded?.getOrNull()?.takeIf { !failed }
    val searching = g.connection == ConnectionState.Connecting
    val broken = faults.filter { it.broken }.mapNotNull { it.part }.toSet()
    val place = Modifier.fillMaxWidth().height(if (isWide()) 236.dp else 310.dp)
    val head: @Composable BoxScope.() -> Unit = {
        if (chosen != null) {
            PartTitle(chosen, g, faults.firstOrNull { it.part == chosen })
            PlainIconButton(Signs.close, stringResource(R.string.cd_whole_glove), { onChoose(null) }, Modifier.align(Alignment.TopEnd).padding(6.dp))
        } else if (told == null) Title(
            stringResource(if (g.connected) R.string.parts_fine else if (searching) R.string.searching_title else R.string.offline_title),
            stringResource(if (g.connected) R.string.parts_hint else if (searching) R.string.searching_body else whyOffline(g)),
        ) else if (model == null || !told.onModel) Title(stringResource(told.title), stringResource(told.text), told.broken)
    }
    if (model != null) {
        val notes = when {
            chosen != null -> if (faults.none { it.part == chosen }) notesOn(chosen, g, signal) else emptyList()
            told?.onModel == true -> listOf(Note(stringResource(told.title), stringResource(told.text), told.part!!.pieces, Alignment.TopStart, bad = told.broken))
            else -> emptyList()
        }
        GloveViewer(model, chosen, onChoose, notes, broken, busyPieces(g), g.connected, stringResource(R.string.cd_glove_model), { failed = true }, place, head)
    } else Box(place, Alignment.Center) {
        // Without the graphics chip there is still the flat drawing.
        if (loaded != null) GloveDrawing(
            { p -> if (!g.connected) PartLook.UNKNOWN else faults.firstOrNull { it.part == p }?.let { if (it.broken) PartLook.BROKEN else PartLook.RESTING } ?: PartLook.FINE },
            g.status?.batteryPercent, g.status?.motors ?: Motor.fitted(g.motors), Modifier.padding(horizontal = 12.dp),
        )
        head()
        if (chosen != null) Text(
            notesOn(chosen, g, signal).joinToString("\n") { "${it.label}  ${it.value}" }, Modifier.align(Alignment.BottomStart).padding(horizontal = 22.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    EvenRows(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp), gap = 4.dp) {
        for (part in CHOICES) ChoicePill(stringResource(part.label), part == chosen, { onChoose(part.takeIf { it != chosen }) }, bad = part in broken, side = 9.dp)
    }
}

@Composable
private fun Title(title: String, text: String, bad: Boolean = false) = Column(
    // What of the model is behind it would only disturb.
    Modifier.padding(start = 12.dp, top = 10.dp, end = 58.dp).background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.8f), Round.label)
        .padding(horizontal = 8.dp, vertical = 4.dp).widthIn(max = 250.dp),
) {
    Text(title, style = MaterialTheme.typography.titleLarge, color = if (bad) AppTheme.extended.critical.text else MaterialTheme.colorScheme.onSurface)
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PartTitle(part: Part, g: GloveState, fault: Fault?) =
    if (fault != null) Title(stringResource(fault.title), stringResource(fault.text), fault.broken)
    else Title(stringResource(part.fullName), stringResource(if (g.connected) R.string.part_fine else R.string.part_unknown))

/** The motors that run at this moment. */
@Composable
private fun busyPieces(g: GloveState): Set<String> {
    val buzz = feltNow(g, headline(g, null))?.buzz.orEmpty()
    val beat = rememberBeat(buzz)
    return motorPieces(if (beat == WHOLE) buzz else listOfNotNull(buzz.getOrNull(beat)))
}

/** The motors of [buzz], as far as the model has them: it has one at each side, one in front and one behind. */
private fun motorPieces(buzz: List<Buzz>): Set<String> {
    val all = buzz.fold(0) { m, b -> m or b.motors }
    return MOTOR_PIECES.filterKeys { all and it.mask != 0 }.values.toSet()
}

private val MOTOR_PIECES = mapOf(
    Motor.FINGER_LEFT to "motor_l", Motor.FINGER_MIDDLE to "motor_f", Motor.FINGER_RIGHT to "motor_r",
    Motor.WRIST_LEFT to "motor_l", Motor.WRIST_MIDDLE to "motor_b", Motor.WRIST_RIGHT to "motor_r",
)

/** What the glove tells about [part], the most important first. */
@Composable
private fun notesOn(part: Part, g: GloveState, signal: Signal?): List<Note> {
    val s = g.status.takeIf { g.connected } ?: return emptyList()
    @Composable fun cm(v: Int) = stringResource(R.string.value_cm, v)
    val facts: List<Pair<String, String>> = when (part) {
        Part.BATTERY -> listOf(
            (s.batteryPercent?.let { stringResource(R.string.battery_percent, it) } ?: "—") to stringResource(if (s.charging) R.string.fact_charging else R.string.fact_charge),
            "20%" to stringResource(R.string.fact_camera_off), "10%" to stringResource(R.string.fact_thermal_off),
        )
        Part.THERMAL -> listOf(
            "${s.hottestC.roundToInt()}°" to stringResource(R.string.fact_hottest), "${s.coldestC.roundToInt()}°" to stringResource(R.string.fact_coldest),
            "${s.triggerC.roundToInt()}°" to stringResource(R.string.fact_warns_from),
        )
        Part.DISTANCE -> listOf(
            (g.nearestCm?.let { cm(it) } ?: "—") to stringResource(whereNearest(g)),
            cm(s.nearCm) to stringResource(R.string.set_grasp), cm(GloveProtocol.NEAR_MAX_CM) to stringResource(R.string.fact_reach),
        )
        Part.CAMERA -> listOfNotNull(
            stringResource(R.string.pictures, s.cameraFps) to stringResource(R.string.fact_per_second),
            signal?.let { stringResource(R.string.value_dbm, it.dbm) to stringResource(signalName(it.bars)) },
            // Only while it is watching does "none" mean that there is none.
            when {
                g.sharp == null -> stringResource(R.string.switch_off)
                g.sharp.seen != null -> stringResource(g.sharp.seen.labelRes)
                g.sharp.state == SharpState.WATCHING -> stringResource(R.string.fact_none_seen)
                else -> "—"
            } to stringResource(R.string.function_sharp),
        )
        Part.MOTORS -> listOfNotNull(
            (if (s.motorCount == s.motorsFitted) stringResource(R.string.fact_all_on) else stringResource(R.string.fact_some_off, s.motorsFitted - s.motorCount)) to stringResource(R.string.part_motors),
            stringResource(R.string.battery_percent, s.strengthPercent) to stringResource(R.string.strength),
            feltNow(g, headline(g, null))?.let { running(it.buzz, s) },
        )
        Part.BOARD -> listOfNotNull(
            s.sensorFirmware to stringResource(R.string.fact_sensor_firmware), s.cameraFirmware?.let { it to stringResource(R.string.fact_camera_firmware) },
            stringResource(if (s.buzzer) R.string.switch_on else R.string.switch_off) to stringResource(R.string.buzzer),
        )
        Part.DISPLAY -> emptyList()
    }
    val running = if (part == Part.MOTORS) motorPieces(feltNow(g, headline(g, null))?.buzz.orEmpty()) else emptySet()
    return facts.zip(listOf(Alignment.BottomStart, Alignment.BottomEnd, Alignment.TopEnd)) { (value, label), at ->
        // The label goes on from the value above it; what motors do now belongs to those that do it.
        Note(value, label.replaceFirstChar { it.lowercase() }, running.takeIf { it.isNotEmpty() && at == Alignment.TopEnd } ?: part.pieces, at)
    }
}

private val SIDES = listOf(R.string.fact_left, R.string.fact_middle, R.string.fact_right)

/** Which motors run now, in a word short enough to stand beside them. */
@Composable
private fun running(buzz: List<Buzz>, s: DeviceStatus): Pair<String, String> {
    val on = Motor.entries.filter { m -> buzz.any { it.motors and m.mask != 0 } }
    if (on.isEmpty()) return stringResource(R.string.fact_still) to stringResource(R.string.fact_now)
    val four = Motor.isFour(s.motors)
    // With six, the two of one side are one place: the model has one motor there.
    val places = on.map { m -> if (four && m == Motor.FINGER_MIDDLE) R.string.fact_front else if (four && m == Motor.WRIST_MIDDLE) R.string.fact_back else SIDES[m.bit % 3] }.distinct()
    val word = when {
        places.size == 1 -> stringResource(places[0])
        on.size == s.motorsFitted -> stringResource(R.string.fact_all)
        else -> stringResource(R.string.fact_count, on.size)
    }
    return word to stringResource(R.string.fact_running)
}
