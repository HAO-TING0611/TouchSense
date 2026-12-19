package edu.saihs.touchsense.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.ble.DeviceRepository
import edu.saihs.touchsense.data.ModeStore
import edu.saihs.touchsense.data.SensingMode
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.DeviceStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class HomeUiState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    val status: DeviceStatus? = null,
    val deviceName: String? = null,
    val mode: SensingMode = SensingMode.TEMPERATURE,
    /** Newest alerts first; Home shows the first two. */
    val recent: List<Alert> = emptyList(),
    val weekCount: Int = 0,
    val weekPeakC: Float? = null,
    val loaded: Boolean = false,
)

private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

class HomeViewModel(private val repo: DeviceRepository, private val modes: ModeStore) : ViewModel() {
    val state: StateFlow<HomeUiState> =
        combine(repo.connection, repo.status, repo.alerts, repo.device, modes.mode) { c, s, alerts, device, mode ->
            val since = System.currentTimeMillis() - WEEK_MS
            val week = alerts.filter { it.timestampMillis >= since }
            HomeUiState(
                connection = c,
                status = s,
                deviceName = device?.name,
                mode = mode,
                recent = alerts.sortedByDescending { it.timestampMillis }.take(2),
                weekCount = week.size,
                weekPeakC = week.maxOfOrNull { it.maxTempC },
                loaded = true,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun setMode(mode: SensingMode) = modes.set(mode)
    fun reconnect() = repo.connect()
}
