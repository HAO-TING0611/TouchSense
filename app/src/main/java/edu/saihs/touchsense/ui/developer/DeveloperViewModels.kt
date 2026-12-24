package edu.saihs.touchsense.ui.developer

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.link.GloveLink
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.Heat
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Motor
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

/** What a page says in place of the thermal image or its temperatures. */
@StringRes
internal fun whyNoImage(linked: Boolean, problem: LinkProblem?): Int =
    if (!linked) R.string.connect_to_view else problem?.textRes ?: R.string.sensor_waiting

// ---------------------------------------------------------------- Sensor view

/** What the sensor view shows: the newest images of both sensors. */
data class SensorViewState(
    val linked: Boolean = true,
    /** The thermal image; stays while paused, and when no new one comes. */
    val heat: Heat? = null,
    /** When it came, on the elapsed-realtime clock; 0 when none came for a while. */
    val cameMs: Long = 0,
    val fps: Float = 0f,
    val distance: Distance? = null,
    /** Why no image comes, if known. */
    val problem: LinkProblem? = null,
    val paused: Boolean = false,
) {
    /** In °C x100. */
    val frame = heat?.frame
    val minC = frame?.min().toCelsius()
    val maxC = frame?.max().toCelsius()
    val avgC = frame?.average().toCelsius()
    val centerC = frame?.let { f -> CENTER.map { f[it] }.average() }.toCelsius()

    /** After something new came. Another thermal image also counts for [fps]. */
    fun next(linked: Boolean, heat: Heat?, distance: Distance?, nowMs: Long): SensorViewState = when {
        !linked -> SensorViewState(linked = false)
        heat == null -> copy(linked = true, distance = distance, fps = 0f, cameMs = 0)
        heat === this.heat -> copy(linked = true, distance = distance)
        else -> {
            val ms = (nowMs - cameMs).coerceAtLeast(1)
            // The time a page was paused or away is not the time between two images: the rate begins anew.
            val rate = if (cameMs == 0L || ms > GloveLink.THERMAL_LATE_MS) 0f else 1000f / ms
            copy(linked = true, heat = heat, cameMs = nowMs, distance = distance, fps = if (fps == 0f || rate == 0f) rate else fps * 0.8f + rate * 0.2f)
        }
    }

    private companion object {
        /** The four pixels in the middle. */
        val CENTER = listOf(Heat.HEIGHT / 2 - 1, Heat.HEIGHT / 2).flatMap { y -> listOf(y * Heat.WIDTH + Heat.WIDTH / 2 - 1, y * Heat.WIDTH + Heat.WIDTH / 2) }

        fun Number?.toCelsius() = (this?.toFloat() ?: 0f) / 100f
    }
}

/** Shows what the two sensors of the glove send while the page is on screen. */
class SensorViewModel(repo: DeviceRepository) : ViewModel() {
    private val paused = MutableStateFlow(false)
    private var newest = SensorViewState()

    val state: StateFlow<SensorViewState> = combine(repo.connection, repo.thermal, repo.distance, repo.problem, paused) { connection, heat, distance, problem, paused ->
        if (!paused) newest = newest.next(connection == ConnectionState.Connected, heat, distance, SystemClock.elapsedRealtime()).copy(problem = problem)
        newest.copy(paused = paused)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), SensorViewState())

    fun togglePause() {
        paused.value = !paused.value
    }
}

// ---------------------------------------------------------------- Live data

/** One reading of the sensor, [atMs] on the elapsed-realtime clock. */
data class Sample(val atMs: Long, val peakLeftC: Float, val peakRightC: Float)

data class LiveDataState(
    val linked: Boolean = false,
    val status: DeviceStatus? = null,
    /** Why there are no temperatures, if known. */
    val problem: LinkProblem? = null,
    /** Readings from the last [LiveDataViewModel.WINDOW_MS], oldest first. */
    val samples: List<Sample> = emptyList(),
)

class LiveDataViewModel(repo: DeviceRepository) : ViewModel() {
    /** Samples the live status twice a second into a rolling one-minute history. */
    private val history = flow {
        var samples = emptyList<Sample>()
        while (true) {
            val now = SystemClock.elapsedRealtime()
            samples = samples.filter { it.atMs >= now - WINDOW_MS }
            repo.status.value?.takeIf { it.sensorOk }?.let { samples = samples + Sample(now, it.peakLeftC, it.peakRightC) }
            emit(samples)
            delay(SAMPLE_MS)
        }
    }

    val state: StateFlow<LiveDataState> = combine(repo.connection, repo.status, repo.problem, history) { connection, status, problem, samples ->
        LiveDataState(connection == ConnectionState.Connected, status, problem, samples)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), LiveDataState())

    companion object {
        const val WINDOW_MS = 60_000L
        private const val SAMPLE_MS = 500L
    }
}

// ---------------------------------------------------------------- Hardware check

data class HardwareCheckState(
    /** Counts the checks. */
    val run: Int = 0,
    val running: Boolean = false,
    /** Results so far, by test item. */
    val results: Map<Int, GloveProtocol.TestResult> = emptyMap(),
    /** The glove's closing line, or why it refused; written by the glove in Chinese. */
    val message: String? = null,
    /** The glove is done and found nothing wrong. */
    val healthy: Boolean = false,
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
                    _state.update { it.copy(running = false, message = r.text, healthy = r.verdict == GloveProtocol.VERDICT_PASS) }
                } else {
                    _state.update { it.copy(results = it.results + (r.item to r)) }
                    waitForNext()
                }
            }
        }
    }

    fun start() {
        val sent = repo.startHardwareCheck()
        _state.update { HardwareCheckState(it.run + 1, running = sent, stopped = !sent) }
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
