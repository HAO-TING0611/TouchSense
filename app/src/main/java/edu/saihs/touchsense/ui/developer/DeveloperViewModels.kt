package edu.saihs.touchsense.ui.developer

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.ble.DeviceRepository
import edu.saihs.touchsense.ble.LiveFrame
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.ui.detail.FRAME_H
import edu.saihs.touchsense.ui.detail.FRAME_W
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

// ---------------------------------------------------------------- Sensor view

/** Why there is no live picture; null while streaming (or waiting for the first frame). */
enum class SensorProblem { NOT_CONNECTED, NO_WIFI, NO_PERMISSION }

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
) {
    override fun equals(other: Any?) = other is SensorViewState && problem == other.problem &&
        frame === other.frame && fps == other.fps && paused == other.paused

    override fun hashCode() = System.identityHashCode(frame)
}

/** Polls the Touch Sensor's live thermal frame over Wi-Fi while the page is on screen. */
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
                    s = s.copy(problem = null, fps = if (s.fps == 0f) instant else s.fps * 0.8f + instant * 0.2f)
                        .withFrame(r.frame)
                    emit(s)
                    delay(FRAME_GAP_MS)
                }
                LiveFrame.Failed -> {
                    lastAt = 0
                    s = s.copy(problem = null, fps = 0f)
                    emit(s)
                    delay(RETRY_MS)
                }
                else -> {
                    lastAt = 0
                    s = SensorViewState(
                        problem = when (r) {
                            LiveFrame.NotConnected -> SensorProblem.NOT_CONNECTED
                            LiveFrame.NoPermission -> SensorProblem.NO_PERMISSION
                            else -> SensorProblem.NO_WIFI
                        },
                    )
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
        const val FRAME_GAP_MS = 100L
        const val RETRY_MS = 1_000L
    }
}

// ---------------------------------------------------------------- Live data

/** One reading of the motors and sensor, [atMs] on the elapsed-realtime clock. */
data class Sample(val atMs: Long, val peakLeftC: Float, val peakRightC: Float, val dutyLeft: Int, val dutyRight: Int)

data class LiveDataState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    val status: DeviceStatus? = null,
    /** Readings from the last [LiveDataViewModel.WINDOW_MS], oldest first. */
    val samples: List<Sample> = emptyList(),
    val nowMs: Long = 0,
)

/** Samples the BLE status (2 Hz from the Touch Sensor) into a rolling one-minute history. */
class LiveDataViewModel(private val repo: DeviceRepository) : ViewModel() {
    val state: StateFlow<LiveDataState> = flow {
        val samples = ArrayDeque<Sample>()
        var lastSampleAt = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val connection = repo.connection.value
            val st = repo.status.value.takeIf { connection == ConnectionState.Connected }
            if (st != null && now - lastSampleAt >= SAMPLE_MS) {
                samples.addLast(Sample(now, st.peakLeftC, st.peakRightC, st.dutyLeft, st.dutyRight))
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
