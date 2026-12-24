package edu.saihs.touchsense.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.ui.glove.GloveState
import edu.saihs.touchsense.ui.glove.GloveVideo
import edu.saihs.touchsense.ui.glove.LiveFusion
import edu.saihs.touchsense.ui.glove.MarkedPicture
import edu.saihs.touchsense.ui.glove.gloveVideo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.combineTransform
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

/**
 * [glove] and [alerts] together. While no page was open, nobody asked for [glove]: it begins with what was true at that time,
 * such as "Can't reach the glove" when the link has long been back. It counts once it fits the [connection] of now.
 */
internal fun homeState(glove: Flow<GloveState>, connection: Flow<ConnectionState>, alerts: Flow<HomeUiState>): Flow<HomeUiState> =
    combineTransform(glove, connection, alerts) { g, c, a -> if (g.connection == c) emit(a.copy(glove = g)) }

class HomeViewModel(private val repo: DeviceRepository, glove: StateFlow<GloveState>, live: LiveFusion) : ViewModel() {
    /** Without the glove, whose state changes many times a second: the list is only made and drawn again when an alert comes or goes. */
    private val alerts = combine(repo.history.alerts, repo.history.seen) { alerts, seen ->
        HomeUiState(recent = alerts.sortedByDescending { it.id }.take(RECENT), new = alerts.count { it.id > seen }, count = alerts.size, loaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    val state: StateFlow<HomeUiState> = homeState(glove, repo.connection, alerts)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState(GloveState(repo.connection.value)))

    val distance: StateFlow<Distance?> = repo.distance

    val lens = live.lens

    /** Two pictures a second are enough to see what is there, and keep the page calm and the phone cool. */
    val video: StateFlow<GloveVideo<MarkedPicture>> = repo.gloveVideo(repo.showPicture, live.marked(everyMs = 500, lookMs = 1_000)) { it.arrivedNs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), GloveVideo.Waiting)

    fun showPicture() = repo.setShowPicture(true)

    fun alertsSeen() { state.value.recent.firstOrNull()?.let { repo.history.setSeen(it.id) } }

    fun reconnect() = repo.start()

    private companion object {
        /** Home spreads out no more than these; the alert page has them all. */
        const val RECENT = 10
    }
}
