package edu.saihs.touchsense.ui.developer

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.LiveFrame
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.detail.FRAME_H
import edu.saihs.touchsense.ui.detail.FRAME_W
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- Sensor view

/** Why there is no live picture; null while streaming (or waiting for the first frame). */
enum class SensorProblem { NOT_CONNECTED }

data class SensorViewState(
    val problem: SensorProblem? = null,
    /** 32x24 frame in °C x100; kept while paused or after a failed request. */
    val frame: ShortArray? = null,
    val minC: Float = 0f,
    val maxC: Float = 0f,
    val avgC: Float = 0f,
    val centerC: Float = 0f,
    val fps: Float = 0f,
    val paused: Boolean = false,
    val distance: Distance? = null,
) {
    override fun equals(other: Any?) = other is SensorViewState && problem == other.problem &&
        frame === other.frame && fps == other.fps && paused == other.paused && distance === other.distance

    override fun hashCode() = System.identityHashCode(frame)
}

/** Shows each thermal frame the glove sends while the page is on screen. */
class SensorViewModel(private val repo: DeviceRepository) : ViewModel() {
    private val paused = MutableStateFlow(false)

    private val stream = flow {
        var s = SensorViewState()
        var lastAt = 0L
        while (true) {
            if (paused.value) {
                delay(200)
                continue
            }
            when (val r = repo.liveFrame()) {
                is LiveFrame.Ok -> {
                    val now = SystemClock.elapsedRealtime()
                    val instant = if (lastAt > 0) 1000f / (now - lastAt).coerceAtLeast(1) else 0f
                    lastAt = now
                    s = s.copy(problem = null, distance = repo.distance.value, fps = if (s.fps == 0f) instant else s.fps * 0.8f + instant * 0.2f)
                        .withFrame(r.frame)
                    emit(s)
                }
                LiveFrame.Failed -> {
                    lastAt = 0
                    s = s.copy(problem = null, distance = repo.distance.value, fps = 0f)
                    emit(s)
                    delay(RETRY_MS)
                }
                LiveFrame.NotConnected -> {
                    lastAt = 0
                    s = SensorViewState(problem = SensorProblem.NOT_CONNECTED)
                    emit(s)
                    delay(RETRY_MS)
                }
            }
        }
    }

    val state: StateFlow<SensorViewState> = combine(stream, paused) { s, p -> s.copy(paused = p) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), SensorViewState())

    fun togglePause() {
        paused.value = !paused.value
    }

    private fun SensorViewState.withFrame(frame: ShortArray): SensorViewState {
        var lo = Int.MAX_VALUE
        var hi = Int.MIN_VALUE
        var sum = 0L
        for (v in frame) {
            lo = minOf(lo, v.toInt()); hi = maxOf(hi, v.toInt()); sum += v
        }
        val cx = FRAME_W / 2
        val cy = FRAME_H / 2
        val center = (frame[(cy - 1) * FRAME_W + cx - 1] + frame[(cy - 1) * FRAME_W + cx] +
            frame[cy * FRAME_W + cx - 1] + frame[cy * FRAME_W + cx]) / 4f
        return copy(frame = frame, minC = lo / 100f, maxC = hi / 100f, avgC = sum / frame.size / 100f, centerC = center / 100f)
    }

    private companion object {
        const val RETRY_MS = 1_000L
    }
}

// ---------------------------------------------------------------- Live data

/** One reading of the sensor, [atMs] on the elapsed-realtime clock. */
data class Sample(val atMs: Long, val peakLeftC: Float, val peakRightC: Float)

data class LiveDataState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    val status: DeviceStatus? = null,
    /** Readings from the last [LiveDataViewModel.WINDOW_MS], oldest first. */
    val samples: List<Sample> = emptyList(),
    val nowMs: Long = 0,
)

/** Samples the live status twice a second into a rolling one-minute history. */
class LiveDataViewModel(private val repo: DeviceRepository) : ViewModel() {
    val state: StateFlow<LiveDataState> = flow {
        val samples = ArrayDeque<Sample>()
        var lastSampleAt = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val connection = repo.connection.value
            val st = repo.status.value.takeIf { connection == ConnectionState.Connected }
            if (st != null && st.sensorOk && now - lastSampleAt >= SAMPLE_MS) {
                samples.addLast(Sample(now, st.peakLeftC, st.peakRightC))
                lastSampleAt = now
            }
            while (samples.isNotEmpty() && samples.first().atMs < now - WINDOW_MS) samples.removeFirst()
            emit(LiveDataState(connection, st, samples.toList(), now))
            delay(TICK_MS)   // ticks faster than samples so the chart scrolls smoothly
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), LiveDataState())

    companion object {
        const val WINDOW_MS = 60_000L
        const val SAMPLE_MS = 500L
        const val TICK_MS = 100L
    }
}

// ---------------------------------------------------------------- Hardware check

data class HardwareCheckState(
    val running: Boolean = false,
    /** Results so far, by test item. */
    val results: Map<Int, GloveProtocol.TestResult> = emptyMap(),
    /** The glove's closing line, or why it refused; written by the glove in Chinese. */
    val message: String? = null,
    /** The results stopped coming before the glove was done. */
    val stopped: Boolean = false,
    val motor: MotorTest = MotorTest(),
)

class HardwareCheckViewModel(private val repo: DeviceRepository) : ViewModel() {
    private val _state = MutableStateFlow(HardwareCheckState())
    val state: StateFlow<HardwareCheckState> = _state.asStateFlow()
    private var timeout: Job? = null
    private var motorTimeout: Job? = null

    init {
        viewModelScope.launch {
            repo.testResults.collect { r ->
                if (r.item == GloveProtocol.TEST_MOTOR) {
                    _state.update { it.copy(motor = it.motor.after(r)) }
                    return@collect
                }
                if (!_state.value.running) return@collect
                if (r.item == GloveProtocol.TEST_ALL && r.verdict != GloveProtocol.VERDICT_RUNNING) {
                    timeout?.cancel()
                    _state.update { it.copy(running = false, message = r.text) }
                } else {
                    _state.update { it.copy(results = it.results + (r.item to r)) }
                    waitForNext()
                }
            }
        }
    }

    fun start() {
        val sent = repo.startHardwareCheck()
        _state.value = HardwareCheckState(running = sent, stopped = !sent)
        if (sent) waitForNext()
    }

    fun testMotor(motor: Motor) {
        // First the state, then the request: the answer may be quick.
        _state.update { it.copy(motor = MotorTest(motor, MotorTest.Phase.WAITING)) }
        motorTimeout?.cancel()
        motorTimeout = viewModelScope.launch {
            if (repo.startMotorTest(motor)) delay(MOTOR_MS)
            _state.update { if (it.motor.busy) it.copy(motor = it.motor.copy(phase = MotorTest.Phase.NO_ANSWER)) else it }
        }
    }

    private fun waitForNext() {
        timeout?.cancel()
        timeout = viewModelScope.launch {
            delay(NEXT_MS)
            _state.update { it.copy(running = false, stopped = true) }
        }
    }

    private companion object {
        const val NEXT_MS = 8_000L
        const val MOTOR_MS = 3_000L   // one second of buzzing and time for the answers
    }
}
