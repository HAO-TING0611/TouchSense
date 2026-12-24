package edu.saihs.touchsense.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.SavedDevice
import edu.saihs.touchsense.link.Signal
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.HeatLevels
import edu.saihs.touchsense.model.Motor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Activity-wide device state + commands (top bar, settings sheet). */
class DeviceViewModel(private val repo: DeviceRepository) : ViewModel() {
    val connection: StateFlow<ConnectionState> = repo.connection
    val status: StateFlow<DeviceStatus?> = repo.status
    val device: StateFlow<SavedDevice?> = repo.device
    val signal: StateFlow<Signal?> = repo.signal
    val lastStatus: StateFlow<DeviceStatus?> = repo.lastStatus

    /** See [edu.saihs.touchsense.link.GloveLink]. */
    fun signalTrace(seconds: Int): List<Int?> = repo.signalTrace(seconds)
    fun drops(): Int = repo.drops()

    private val _messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** One-off snackbar messages (string resource ids). */
    val messages: SharedFlow<Int> = _messages

    /** Ends when the glove has refused, or has taken it and [status] says so ([done]): then a page can show the status again. */
    private fun command(@StringRes success: Int? = null, done: (DeviceStatus) -> Boolean = { true }, block: suspend () -> Boolean) = viewModelScope.launch {
        val ok = block()
        if (!ok) _messages.emit(if (status.value == null) R.string.msg_not_connected else R.string.msg_not_accepted)
        else if (success != null) _messages.emit(success)
        // The status follows the glove's answer within a few ms.
        if (ok) withTimeoutOrNull(1_000) { status.first { it == null || done(it) } }
    }

    fun setFunction(function: GloveFunction, on: Boolean) = command { repo.setFunction(function, on) }
    fun setMotor(motor: Motor, enabled: Boolean) = command { repo.setMotorEnabled(motor, enabled) }
    fun setStrength(value: Int) = command(done = { it.motorStrength == value }) { repo.setMotorStrength(value) }
    fun setBuzzer(on: Boolean) = command { repo.setBuzzer(on) }
    fun setNearDistance(cm: Int) = command(done = { it.nearCm == cm }) { repo.setNearDistance(cm) }
    fun selfTest() = command(R.string.msg_testing_motors) { repo.testMotors() }

    /** The motor that runs now because of [selfTest]: the glove names each one as it starts it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val triedMotor: Flow<Motor?> = repo.testResults.filter { it.item == GloveProtocol.TEST_MOTOR_SEQUENCE }.transformLatest { r ->
        emit(Motor.entries.find { r.verdict == GloveProtocol.VERDICT_RUNNING && it.bit + 1 == r.value shr 8 })
        delay(SEQUENCE_ON_MS)
        emit(null)
    }

    /** What the user has just set, until the glove has taken or refused it. */
    private val editedLevels = MutableStateFlow<HeatLevels?>(null)

    /** The alert levels as the user sets them, else the glove's own; without a link the last ones known. */
    val levels: StateFlow<HeatLevels> = combine(editedLevels, status.mapNotNull { it?.levels }.onStart { emit(HeatLevels.DEFAULT) }) { edited, own -> edited ?: own }
        .stateIn(viewModelScope, SharingStarted.Eagerly, HeatLevels.DEFAULT)

    init {
        viewModelScope.launch {
            editedLevels.sendLast { new -> command(done = { it.levels == new }) { repo.setLevels(new) }.join() }
        }
    }

    fun setLevels(new: HeatLevels) { editedLevels.value = new }

    fun clearHistory() = viewModelScope.launch {
        repo.history.clear()
        _messages.emit(R.string.msg_history_cleared)
    }

    /** Deletes an alert and offers Undo through [undoable]. */
    fun deleteAlert(id: Long) = viewModelScope.launch {
        val removed = repo.history.delete(id) ?: return@launch
        _undoable.emit(Undoable(R.string.msg_alert_deleted) { viewModelScope.launch { repo.history.restore(removed) } })
    }

    data class Undoable(@param:StringRes val message: Int, val undo: () -> Unit)
    private val _undoable = MutableSharedFlow<Undoable>(extraBufferCapacity = 4)
    val undoable: SharedFlow<Undoable> = _undoable
    fun forget() = repo.forget()
    fun connect() = repo.start()
    fun select(device: SavedDevice) = repo.select(device)

    private companion object {
        /** How long each motor runs (firmware/sensor/src/core/bench.cpp). */
        const val SEQUENCE_ON_MS = 500L
    }
}

/**
 * Gives [send] what the user has set, and forgets it when that has ended, also after a refusal: the page then shows the
 * glove's own value again. One tap is one degree, so there are often several in a row: only the last one is sent.
 */
@OptIn(FlowPreview::class)
internal suspend fun <T : Any> MutableStateFlow<T?>.sendLast(calmMs: Long = 700, send: suspend (T) -> Unit) =
    // debounce has to see the null too: it replaces a value that waits there since the last sending and was taken back.
    debounce(calmMs).filterNotNull().collect { new ->
        send(new)
        compareAndSet(new, null)
    }
