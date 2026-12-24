package edu.saihs.touchsense.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.ui.glove.GloveState
import edu.saihs.touchsense.ui.glove.GloveVideo
import edu.saihs.touchsense.ui.glove.Lens
import edu.saihs.touchsense.ui.glove.LiveFusion
import edu.saihs.touchsense.ui.glove.MarkedPicture
import edu.saihs.touchsense.ui.glove.gloveState
import edu.saihs.touchsense.ui.glove.gloveVideo
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class HomeUiState(
    val glove: GloveState = GloveState(),
    /** The newest alerts, the newest first. */
    val recent: List<Alert> = emptyList(),
    /** Alerts since the user last looked at them. */
    val new: Int = 0,
    /** All alerts there are. */
    val count: Int = 0,
    val loaded: Boolean = false,
)

class HomeViewModel(private val repo: DeviceRepository, live: LiveFusion) : ViewModel() {
    val state: StateFlow<HomeUiState> = combine(repo.gloveState(), repo.alerts, repo.seenAlert) { glove, alerts, seen ->
        HomeUiState(glove, alerts.sortedByDescending { it.id }.take(RECENT), alerts.count { it.id > seen }, alerts.size, loaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    val distance: StateFlow<Distance?> = repo.distance

    val lens = Lens(live.calibration.calib.camera)

    /** Two pictures a second are enough to see what is there, and keep the page calm and the phone cool. */
    val video: StateFlow<GloveVideo<MarkedPicture>> = repo.gloveVideo(repo.showPicture, live.marked(everyMs = 500, lookMs = 1_000)) { it.arrivedNs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), GloveVideo.Waiting)

    fun showPicture() = repo.setShowPicture(true)

    fun alertsSeen() { state.value.recent.firstOrNull()?.let { repo.setAlertSeen(it.id) } }

    fun reconnect() = repo.connect()

    private companion object {
        /** Home spreads out no more than these; the alert page has them all. */
        const val RECENT = 10
    }
}
