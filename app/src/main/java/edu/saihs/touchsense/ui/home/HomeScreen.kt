package edu.saihs.touchsense.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.SharpState
import edu.saihs.touchsense.model.SharpStatus
import edu.saihs.touchsense.ui.components.AppName
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.LinkSigns
import edu.saihs.touchsense.ui.components.MARGIN
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.NoteRow
import edu.saihs.touchsense.ui.components.SampleData
import edu.saihs.touchsense.ui.components.SectionHead
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TextAction
import edu.saihs.touchsense.ui.components.TopLine
import edu.saihs.touchsense.ui.components.functionIcon
import edu.saihs.touchsense.ui.components.rememberPullUp
import edu.saihs.touchsense.ui.glove.Fault
import edu.saihs.touchsense.ui.glove.FeltLine
import edu.saihs.touchsense.ui.glove.GlovePicture
import edu.saihs.touchsense.ui.glove.GloveState
import edu.saihs.touchsense.ui.glove.GloveVideo
import edu.saihs.touchsense.ui.glove.Lens
import edu.saihs.touchsense.ui.glove.MarkedPicture
import edu.saihs.touchsense.ui.glove.OfflineCard
import edu.saihs.touchsense.ui.glove.Readings
import edu.saihs.touchsense.ui.glove.SightPicture
import edu.saihs.touchsense.ui.glove.TAG_ROOM
import edu.saihs.touchsense.ui.glove.Trouble
import edu.saihs.touchsense.ui.glove.faultsOf
import edu.saihs.touchsense.ui.glove.headline
import edu.saihs.touchsense.ui.glove.rememberWarning
import edu.saihs.touchsense.ui.theme.Round
import edu.saihs.touchsense.ui.theme.Sight
import edu.saihs.touchsense.ui.theme.TouchSenseTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What is in front of the hand now; below it the glove's three functions and the newest alerts. */
@Composable
fun HomeScreen(
    state: HomeUiState,
    alertsSpread: Boolean,
    video: GloveVideo<MarkedPicture>,
    distance: StateFlow<Distance?>,
    lens: Lens,
    onSwitch: (GloveFunction, Boolean) -> Unit,
    onOpenPicture: () -> Unit,
    onShowPicture: () -> Unit,
    onSpreadAlerts: (Boolean) -> Unit,
    onAlertsSeen: () -> Unit,
    onAlertClick: (Alert) -> Unit,
    onSeeAllAlerts: () -> Unit,
    onDeviceClick: () -> Unit,
    onReconnect: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val g = state.glove
    val spread = alertsSpread && state.recent.size > 1
    // While the alerts are folded, a swipe up only scrolls.
    val pull = rememberPullUp(spread, onSeeAllAlerts)
    CardPage(
        contentPadding,
        top = { NameAndSigns(g, onDeviceClick) },
        main = { if (g.connected || g.pausing) Now(g, video, distance, lens, onOpenPicture, onShowPicture, onDeviceClick) else OfflineCard(g, onReconnect) },
        more = {
            Functions(g, onSwitch)
            if (state.recent.isNotEmpty()) AlertStack(state.recent, state.new, state.count, spread, onSpreadAlerts, pull, onAlertsSeen, onAlertClick, onSeeAllAlerts)
            else Column {
                SectionHead(stringResource(R.string.alerts), Modifier.heightIn(min = 48.dp))
                if (state.loaded) NoAlertsYet()
            }
        },
        pull = pull,
    )
}

/** Name at the left, link and battery at the right: one slim line, so that the picture can begin right below it. */
@Composable
private fun NameAndSigns(g: GloveState, onClick: () -> Unit) = TopLine(start = 16.dp) {
    AppName(Modifier.weight(1f), g.connection)
    LinkSigns(
        g, Modifier.clip(Round.press).clickable(role = Role.Button, onClickLabel = stringResource(R.string.nav_device), onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp),
    )
}

// ---------------------------------------------------------------- What the glove sees

/** Labels on this picture; the page with the large one shows them all. */
private const val LABELS = 3

@Composable
private fun Now(g: GloveState, video: GloveVideo<MarkedPicture>, distance: StateFlow<Distance?>, lens: Lens, onOpen: () -> Unit, onShowPicture: () -> Unit, onFault: () -> Unit) {
    val resting = g.status?.cameraOff == true
    val live = (video as? GloveVideo.Live)?.takeIf { !resting }
    val h = headline(g, live?.takeIf { it.ageS == 0 }?.picture?.scene)
    val warning = rememberWarning(g, h)
    val c = MaterialTheme.colorScheme
    MainCard(color = warning?.solid ?: c.surfaceContainerLowest, contentColor = warning?.onSolid ?: c.onSurface) {
        if (video != GloveVideo.Hidden) SightPicture(video, live?.picture?.bitmap?.let { it.width / it.height.toFloat() }, resting, distance) {
            GlovePicture(
                it, lens, g.status, LABELS,
                Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.cd_open_glove_view), role = Role.Button, onClick = onOpen),
                topRight = if (live?.ageS == 0) Size(60f, 60f) else TAG_ROOM,
            )
            // Things to grasp are mostly low in the picture; up here it hides the least.
            if (live?.ageS == 0) Box(Modifier.align(Alignment.TopEnd).padding(12.dp).size(40.dp).background(Sight.ground.copy(alpha = 0.72f), Round.press), Alignment.Center) {
                Icon(Signs.enlarge, null, Modifier.size(19.dp), tint = Sight.on)
            }
        }
        Readings(g, h, warning)
        if (warning != null) FeltLine(g, h)
        else if (video == GloveVideo.Hidden) TextAction(stringResource(R.string.show_picture), onShowPicture, Modifier.padding(start = 10.dp, bottom = 6.dp))
    }
    Trouble(g, video, onFault)
}

// ---------------------------------------------------------------- What a finger can switch

@Composable
private fun Functions(g: GloveState, onSwitch: (GloveFunction, Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = MARGIN).height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
        for (f in GloveFunction.entries) {
            val on = g.on(f)
            FunctionPill(f, on, f in g.pending, if (on == true) held(f, g) else null, g.connected, { onSwitch(f, it) }, Modifier.weight(1f).fillMaxHeight())
        }
    }

/** Why a function that is switched on does nothing now. */
fun held(f: GloveFunction, g: GloveState): Int? {
    val faults = faultsOf(g)
    if (Fault.TESTING in faults) return R.string.switch_paused
    val s = g.status
    return when (f) {
        GloveFunction.TEMPERATURE -> R.string.switch_paused.takeIf { Fault.NO_THERMAL in faults }
        GloveFunction.GRASP -> R.string.switch_paused.takeIf { s?.distanceOk == false }
        GloveFunction.SHARP -> when {
            g.sharpProblem != null || g.sharp?.state == SharpState.LOW_BATTERY || s?.distanceOk == false -> R.string.switch_paused
            g.sharp?.state == SharpState.STARTING -> R.string.switch_starting
            else -> null
        }
    }.takeIf { g.connected }
}

/**
 * One function of the glove; the whole pill is the switch. Switched on it is raised and its sign stands on teal; switched
 * off it lies flat. Below its name stands a word only when something is different from what the switch says; there is room
 * for it, so that nothing on the page moves.
 */
@Composable
private fun FunctionPill(f: GloveFunction, on: Boolean?, pending: Boolean, held: Int?, linked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    // The glove mostly answers at once; only a slow answer needs a word.
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(pending) { slow = false; if (pending) { delay(600); slow = true } }
    val word = when { slow -> R.string.switch_sending; on == false -> R.string.switch_off; pending -> null; else -> held }
    val works = on == true && held == null
    val ground by animateColorAsState(if (on == true) c.surfaceBright else c.surfaceContainer, label = "pill")
    val capsule by animateColorAsState(
        when { on != true -> c.surfaceContainer; slow -> c.primaryContainer; works -> c.primary; else -> c.surfaceContainer }, label = "capsule",
    )
    val sign = when { on != true || !works -> c.onSurfaceVariant; slow -> c.onPrimaryContainer; else -> c.onPrimary }
    Column(
        modifier.graphicsLayer { alpha = if (on == null) 0.6f else 1f }.clip(Round.press).background(ground)
            .toggleable(value = on == true, enabled = linked && on != null, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 76.dp).padding(horizontal = 8.dp, vertical = if (word == null) 9.dp else 5.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(48.dp, if (word == null) 28.dp else 24.dp).background(if (on == true) capsule else Color.Transparent, Round.press), Alignment.Center) { Icon(functionIcon(f), null, Modifier.size(21.dp), tint = sign) }
        val name = stringResource(functionName(f))
        val style = MaterialTheme.typography.labelMedium
        // It gets smaller before it breaks inside a word.
        Text(
            name, Modifier.padding(top = if (word == null) 3.dp else 1.dp), color = if (works) c.onSurface else c.onSurfaceVariant, textAlign = TextAlign.Center, style = style,
            maxLines = if (' ' in name) 2 else 1, autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
        )
        if (word != null) Text(stringResource(word), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium), color = c.onSurfaceVariant, maxLines = 1)
    }
}

fun functionName(f: GloveFunction) = when (f) {
    GloveFunction.TEMPERATURE -> R.string.function_temperature
    GloveFunction.GRASP -> R.string.function_grasp
    GloveFunction.SHARP -> R.string.function_sharp
}

@Composable
private fun NoAlertsYet() = InfoCard {
    NoteRow(stringResource(R.string.no_alerts_yet), stringResource(R.string.no_alerts_body)) { Icon(Signs.bell, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Preview(showSystemUi = true)
@Composable
private fun HomePreview() = TouchSenseTheme {
    Surface(color = MaterialTheme.colorScheme.background) {
        HomeScreen(
            HomeUiState(
                GloveState(ConnectionState.Connected, SampleData.status, GloveFunction.entries.toSet(), SharpStatus(SharpState.WATCHING), nearestCm = 23, direction = Direction.LEFT, signalBars = 3),
                recent = SampleData.alerts, new = 3, count = 22, loaded = true,
            ),
            alertsSpread = false,
            GloveVideo.Waiting, MutableStateFlow(null), Lens(FusionCalib.Camera(640, 480, 500.0, 500.0, 319.5, 239.5, DoubleArray(5), true)),
            { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {},
        )
    }
}
