package edu.saihs.touchsense.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.SavedDevice
import edu.saihs.touchsense.link.Signal
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Motor
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Activity-wide device state + commands (top bar, settings sheet). */
class DeviceViewModel(private val repo: DeviceRepository) : ViewModel() {
    val connection: StateFlow<ConnectionState> = repo.connection
    val status: StateFlow<DeviceStatus?> = repo.status
    val device: StateFlow<SavedDevice?> = repo.device
    val signal: StateFlow<Signal?> = repo.signal
    val motors: StateFlow<Int> = repo.motors

    /** See [edu.saihs.touchsense.link.GloveLink]. */
    fun signalTrace(seconds: Int): List<Int?> = repo.signalTrace(seconds)
    fun drops(): Int = repo.drops()

    private val _messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** One-off snackbar messages (string resource ids). */
    val messages: SharedFlow<Int> = _messages

    private fun command(@StringRes success: Int?, block: suspend () -> Boolean) = viewModelScope.launch {
        val ok = block()
        if (!ok) _messages.emit(if (status.value == null) R.string.msg_not_connected else R.string.msg_not_accepted)
        else if (success != null) _messages.emit(success)
    }

    fun setFunction(function: GloveFunction, on: Boolean) = command(null) { repo.setFunction(function, on) }
    fun setMotor(motor: Motor, enabled: Boolean) = command(null) { repo.setMotorsEnabled(motor.mask, enabled) }
    /** The two that a glove with four motors does not have. */
    fun switchOnWristSides() = command(null) { repo.setMotorsEnabled(Motor.SIX xor Motor.FOUR, true) }
    fun setStrength(value: Int) = command(null) { repo.setMotorStrength(value) }
    fun setBuzzer(on: Boolean) = command(null) { repo.setBuzzer(on) }
    fun setNearDistance(cm: Int) = command(null) { repo.setNearDistance(cm) }
    fun selfTest() = command(if (Motor.isFour(motors.value)) R.string.msg_testing_motors_four else R.string.msg_testing_motors) { repo.testMotors() }
    fun setLevels(caution: Float, warning: Float, critical: Float, cold: Float) =
        command(null) { repo.setLevels(caution, warning, critical, cold) }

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
    fun select(device: SavedDevice) = repo.select(device)
    fun disconnect() = repo.disconnect()
}
