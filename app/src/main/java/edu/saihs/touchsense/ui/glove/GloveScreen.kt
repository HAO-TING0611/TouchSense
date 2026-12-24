package edu.saihs.touchsense.ui.glove

import android.app.ActivityManager
import android.opengl.GLSurfaceView
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.fusion.FusionMode
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.scene.Scene
import edu.saihs.touchsense.ui.components.BackLine
import edu.saihs.touchsense.ui.components.CalibrationSign
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.ChoicePill
import edu.saihs.touchsense.ui.components.EvenRows
import edu.saihs.touchsense.ui.components.HandMap
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.InfoRow
import edu.saihs.touchsense.ui.components.MARGIN
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.NoteRow
import edu.saihs.touchsense.ui.components.rememberBeat
import edu.saihs.touchsense.ui.theme.Sight
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

class GloveViewModel(private val repo: DeviceRepository, live: LiveFusion) : ViewModel() {
    val calibration = live.calibration
    val lens = Lens(calibration.calib.camera)
    val state: StateFlow<GloveState> = repo.gloveState().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GloveState())
    val distance: StateFlow<Distance?> = repo.distance

    /** Only the one that is shown is collected, and computed. */
    val marked: StateFlow<GloveVideo<MarkedPicture>> = video(live.marked(everyMs = 100, lookMs = 400)) { it.arrivedNs }
    val fused: StateFlow<GloveVideo<FusionPicture>> = video(live.fused()) { it.arrivedNs }

    private fun <P : Any> video(pictures: Flow<P>, arrivedNs: (P) -> Long) = repo.gloveVideo(flowOf(true), pictures, arrivedNs)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000, replayExpirationMillis = 0), GloveVideo.Waiting)

    val showOnHome: StateFlow<Boolean> = repo.showPicture
    fun setShowOnHome(on: Boolean) = repo.setShowPicture(on)
    fun reconnect() = repo.connect()
}

/** The ways to look at the glove's picture. [fusion]: drawn by [FusionRenderer]; null: the camera's picture with marks. */
private enum class Kind(@param:StringRes val label: Int, @param:StringRes val text: Int, val fusion: FusionMode?) {
    MARKS(R.string.mode_marks, R.string.mode_marks_desc, null),
    OVERLAY(R.string.fusion_mode_overlay, R.string.mode_overlay_desc, FusionMode.OVERLAY),
    THERMAL(R.string.fusion_mode_thermal, R.string.mode_thermal_desc, FusionMode.THERMAL),
    DEPTH(R.string.fusion_mode_depth, R.string.mode_depth_desc, FusionMode.DEPTH),
}

/** The glove's picture as large as the phone allows, and all about it. [details]: also how old the data is and how long the phone worked on it. */
@Composable
fun GloveScreen(vm: GloveViewModel, details: Boolean, onBack: () -> Unit, contentPadding: PaddingValues = PaddingValues()) {
    val g by vm.state.collectAsStateWithLifecycle()
    var kind by rememberSaveable { mutableStateOf(Kind.MARKS) }
    CardPage(
        contentPadding,
        top = { BackLine(stringResource(R.string.glove_view), onBack) },
        main = {
            if (!g.connected && !g.pausing) OfflineCard(g, vm::reconnect)
            else kind.fusion.let { if (it == null) Marked(vm, g, details) else Fused(vm, g, it, details) }
        },
        more = {
            Column(Modifier.padding(horizontal = MARGIN), Arrangement.spacedBy(6.dp)) {
                EvenRows { for (k in Kind.entries) ChoicePill(stringResource(k.label), k == kind, { kind = k }, side = 8.dp) }
                Text(stringResource(kind.text), Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val unreadable = vm.calibration.unreadable
            if (unreadable || vm.calibration.calib.nominal) InfoCard {
                NoteRow(stringResource(if (unreadable) R.string.calib_unreadable else R.string.calib_missing), stringResource(R.string.calib_missing_text)) { Beside { CalibrationSign(measured = false) } }
            }
            InfoCard {
                g.status?.takeIf { g.connected }?.let { s ->
                    feltNow(g, headline(g, null))?.let { felt ->
                        val (word, why) = told(felt, g, s.motorCount)
                        NoteRow(word, why) { Beside { HandMap(felt.buzz, rememberBeat(felt.buzz), s.motors) } }
                    }
                }
                val showOnHome by vm.showOnHome.collectAsStateWithLifecycle()
                InfoRow(Modifier.toggleable(showOnHome, role = Role.Switch, onValueChange = vm::setShowOnHome)) {
                    Text(stringResource(R.string.show_on_home), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(showOnHome, null)
                }
            }
        },
    )
}

@Composable
private fun Marked(vm: GloveViewModel, g: GloveState, details: Boolean) {
    val video by vm.marked.collectAsStateWithLifecycle()
    val live = video as? GloveVideo.Live
    Seen(vm, g, video, live?.picture?.bitmap?.let { it.width / it.height.toFloat() }, live?.picture?.scene?.takeIf { live.ageS == 0 }, live?.picture?.work.takeIf { details }) {
        GlovePicture(it, vm.lens, g.status, labels = 8, Modifier.fillMaxSize(), topRight = if ((live?.ageS ?: 0) > 0) TAG_ROOM else Size.Zero)
    }
}

@Composable
private fun Fused(vm: GloveViewModel, g: GloveState, mode: FusionMode, details: Boolean) {
    val video by vm.fused.collectAsStateWithLifecycle()
    val picture = (video as? GloveVideo.Live)?.picture
    val context = LocalContext.current
    val canDraw = remember { context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion >= 0x30000 }
    val renderer = remember { FusionRenderer(vm.calibration.calib, vm.lens.zoom) }
    val description = stringResource(R.string.cd_fusion_image)
    Seen(vm, g, video, picture?.frame?.let { it.width / it.height.toFloat() }, null, picture?.work.takeIf { details }) {
        if (!canDraw) Text(stringResource(R.string.fusion_no_gl), Modifier.align(Alignment.Center).padding(24.dp), color = Sight.on, textAlign = TextAlign.Center)
        else AndroidView(
            factory = { c ->
                GLSurfaceView(c).apply {
                    setEGLContextClientVersion(3)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                }
            },
            update = { view ->
                renderer.picture = it
                renderer.mode = mode
                view.requestRender()
            },
            modifier = Modifier.fillMaxSize().semantics { contentDescription = description },
        )
    }
}

/** The main card with the picture and the two numbers, and what is wrong with it. [scene]: what is marked on it. */
@Composable
private fun <P> Seen(vm: GloveViewModel, g: GloveState, video: GloveVideo<P>, ratio: Float?, scene: Scene?, work: Work?, picture: @Composable BoxScope.(P) -> Unit) {
    val h = headline(g, scene)
    val warning = rememberWarning(g, h)
    val c = MaterialTheme.colorScheme
    MainCard(color = warning?.solid ?: c.surfaceContainerLowest, contentColor = warning?.onSolid ?: c.onSurface) {
        SightPicture(video, ratio, g.status?.cameraOff == true, vm.distance, picture = picture)
        Readings(g, h, warning, explain = true)
    }
    Trouble(g, video, null)
    if (work != null) InfoCard { InfoRow { Details(work) } }
}

/** For the developer: how much older than the picture the data under it is, and what the phone needs per picture. */
@Composable
private fun Details(w: Work) {
    @Composable fun ms(v: Int?) = v?.let { stringResource(R.string.fusion_ms, it) } ?: "—"
    Text(
        stringResource(R.string.fps, w.fps) + "\n" + stringResource(R.string.fusion_work, ms(w.tofAgeMs), ms(w.thermalAgeMs), ms(w.recognitionMs), ms(w.fusionMs), ms(w.markMs)),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
