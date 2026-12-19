package edu.saihs.touchsense.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import edu.saihs.touchsense.R
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.ble.BleProtocol
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.ble.DeviceRepository
import edu.saihs.touchsense.ble.SavedDevice
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Side
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Activity-wide device state + commands (top bar, settings sheet). */
class DeviceViewModel(private val repo: DeviceRepository) : ViewModel() {
    val connection: StateFlow<ConnectionState> = repo.connection
    val status: StateFlow<DeviceStatus?> = repo.status
    val device: StateFlow<SavedDevice?> = repo.device
    val info: StateFlow<BleProtocol.DeviceInfo?> = repo.info

    private val _messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** One-off snackbar messages (string resource ids). */
    val messages: SharedFlow<Int> = _messages

    private fun command(@StringRes success: Int?, block: suspend () -> Boolean) = viewModelScope.launch {
        val ok = block()
        if (!ok) _messages.emit(R.string.msg_not_connected)
        else if (success != null) _messages.emit(success)
    }

    fun setTrigger(c: Float) = command(null) { repo.setTrigger(c) }
    fun setMotor(side: Side, enabled: Boolean) = command(null) { repo.setMotorEnabled(side, enabled) }
    fun selfTest() = command(R.string.msg_testing_motors) { repo.selfTest() }
    fun setWifi(ssid: String, password: String) = command(R.string.msg_hotspot_saved) { repo.setWifi(ssid, password) }
    fun clearWifi() = command(R.string.msg_hotspot_forgotten) { repo.clearWifi() }
    fun setLevels(caution: Float, warning: Float, critical: Float) =
        command(R.string.msg_levels_saved) { repo.setLevels(caution, warning, critical) }
    /** Same as [setLevels] without the "saved" message (for edits that save as you go). */
    fun setLevelsQuietly(caution: Float, warning: Float, critical: Float) =
        command(null) { repo.setLevels(caution, warning, critical) }

    fun clearHistory() = viewModelScope.launch {
        repo.clearHistory()
        _messages.emit(R.string.msg_history_cleared)
    }

    /** Deletes an alert and offers Undo through [undoable]. */
    fun deleteAlert(id: Long) = viewModelScope.launch {
        val removed = repo.deleteAlert(id) ?: return@launch
        _undoable.emit(Undoable(R.string.msg_alert_deleted) { viewModelScope.launch { repo.restoreAlert(removed) } })
    }

    data class Undoable(@param:StringRes val message: Int, val undo: () -> Unit)
    private val _undoable = MutableSharedFlow<Undoable>(extraBufferCapacity = 4)
    val undoable: SharedFlow<Undoable> = _undoable
    fun forget() = repo.forget()
    val userDisconnected: StateFlow<Boolean> = repo.userDisconnected
    fun connect() = repo.connect()
    fun retrySnapshots() = repo.retrySnapshots()
    fun disconnect() = repo.disconnect()
}
