package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.Feature
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import okio.ByteString.Companion.toByteString
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/**
 * The control connection to the glove (WebSocket 81). It has no Android dependency,
 * so the unit tests run it against a real local WebSocket server.
 */
class GloveLink {
    private val _state = MutableStateFlow(LinkState())
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _thermal = MutableStateFlow<Heat?>(null)
    /** The newest thermal image (about 4 a second); null when there is none from the last 2 seconds. */
    val thermal: StateFlow<Heat?> = _thermal.asStateFlow()

    private val _distance = MutableStateFlow<Distance?>(null)
    /** The newest distance image (up to 15 a second); null when there is none. The glove sends them only while something collects this. */
    val distance: StateFlow<Distance?> = _distance.asStateFlow()

    private val signals = SignalLog()
    private val _signal = MutableStateFlow<Signal?>(null)
    /** How good the link is; null without one, or when the glove doesn't tell. */
    val signal: StateFlow<Signal?> = _signal.asStateFlow()

    private val _last = MutableStateFlow<LastLink?>(null)
    /** What was known when the link broke last; null as long as it hasn't. */
    val last: StateFlow<LastLink?> = _last.asStateFlow()

    /** The signal in each of the last [seconds], the oldest first; null where nothing was heard from the glove. */
    fun signalTrace(seconds: Int): List<Int?> = signals.trace(seconds, nowMs())

    /** How often the link broke in the last ten minutes. */
    fun drops(): Int = signals.drops(nowMs())

    /** For another glove, or another way to it. */
    fun forgetSignal() {
        signals.clear()
        _last.value = null
    }

    /** Things to handle in the order they arrive, for the alert history. */
    sealed interface Report {
        class Frame(val heat: Heat) : Report
        class Alert(val alert: GloveProtocol.TempAlert) : Report
        class Sharp(val alert: GloveProtocol.SharpAlert) : Report
        data object Closed : Report
    }

    private val _reports = MutableSharedFlow<Report>(extraBufferCapacity = 64)
    val reports: SharedFlow<Report> = _reports

    private val _wantedFeatures = MutableStateFlow<Int?>(null)
    /** Switch positions sent to the glove but not yet confirmed by its status; null when settled. */
    val wantedFeatures: StateFlow<Int?> = _wantedFeatures.asStateFlow()

    private val paramReplies = MutableSharedFlow<GloveProtocol.ParamValue>(extraBufferCapacity = 16)
    private val _testReplies = MutableSharedFlow<GloveProtocol.TestResult>(extraBufferCapacity = 16)
    val testReplies: SharedFlow<GloveProtocol.TestResult> = _testReplies
    private val paramLock = Mutex()

    @Volatile private var socket: WebSocket? = null
    private val seq = AtomicInteger()

    // Only used while a session handles its messages one by one.
    private var askedAt = 0L
    private var askedStreams = 0
    private var thermalAt = 0L
    private var distanceAt = 0L
    private var distanceFilter = DistanceFilter()
    /** The distance that came with the last temperature warning, and when. While no page shows the distances there is no other. */
    private var alertMm: Int? = null
    private var alertAt = 0L
    /** The glove warns of the higher heat level, so the app's own critical level may be next. That entry needs a distance, too. */
    private var veryHot = false

    /** Stays connected, retrying every second, until the calling coroutine is cancelled. */
    suspend fun run(host: String, port: Int = CONTROL_PORT, sockets: SocketFactory? = null) {
        // The camera board sends 5 heartbeats a second, so silence means the link is dead.
        stayConnected(host, port, sockets, newestOnly = false, ::onOpen, ::onClosed) { bytes, _ -> onMessage(bytes.toByteArray()) }
    }

    private fun onOpen(ws: WebSocket) {
        socket = ws
        askedAt = nowMs() - ASK_MS
        thermalAt = nowMs()
    }

    private fun onClosed() {
        socket = null
        if (_state.value.open) {
            _last.value = LastLink(_signal.value, lowBattery = _state.value.cameraOff)
            signals.lost(nowMs())
        }
        _signal.value = null
        _state.value = LinkState()
        clearImages()
        veryHot = false
        _wantedFeatures.value = null
        _reports.tryEmit(Report.Closed)
    }

    private fun onMessage(data: ByteArray) {
        val m = GloveProtocol.decode(data) ?: return
        if (_state.value.incompatible) return
        when (m.type) {
            GloveProtocol.STATUS, GloveProtocol.HEARTBEAT -> {
                if (GloveProtocol.version(m.payload) != GloveProtocol.VERSION) {
                    _state.value = LinkState(open = true, incompatible = true)
                    clearImages()
                } else if (m.type == GloveProtocol.STATUS) {
                    GloveProtocol.parseStatus(m.payload)?.let(::onStatus)
                } else {
                    GloveProtocol.parseHeartbeat(m.payload)?.let(::onHeartbeat)
                }
            }
            GloveProtocol.THERMAL_FRAME -> {
                // The distance of the warning is only for when no images come. Images that show nothing near are an answer, too.
                val seen = _distance.value
                val mm = if (seen != null) seen.nearestMm else alertMm.takeIf { nowMs() - alertAt <= DISTANCE_LATE_MS }
                GloveProtocol.parseThermal(m.payload, was = _thermal.value?.hotSide ?: Direction.AHEAD, mm)?.let { heat ->
                    thermalAt = nowMs()
                    _thermal.value = heat
                    _reports.tryEmit(Report.Frame(heat))
                }
            }
            GloveProtocol.TOF_FRAME -> GloveProtocol.parseDistance(m.payload)?.let { zones ->
                distanceAt = nowMs()
                // After a pause, what was there before it must not get into the result. The first image counts twice, so
                // that there is a median at once, as in Glove::onTof: an object in front must not read as "nothing is near".
                if (_distance.value == null) distanceFilter = DistanceFilter().apply { next(zones) }
                _distance.value = distanceFilter.next(zones)
            }
            GloveProtocol.EVENT -> {
                GloveProtocol.parseTempAlert(m.payload)?.let {
                    // A distance sensor that has stopped still gives its last value.
                    alertMm = it.distanceMm.takeIf { _state.value.glove?.has(GloveStatus.ERR_TOF) != true }
                    alertAt = nowMs()
                    if (it.level == GloveProtocol.TempLevel.VERY_HOT) veryHot = it.on
                    _reports.tryEmit(Report.Alert(it))
                }
                GloveProtocol.parseSharpAlert(m.payload)?.let { _reports.tryEmit(Report.Sharp(it)) }
            }
            GloveProtocol.PARAM_VALUE -> GloveProtocol.parseParam(m.payload)?.let { p ->
                if (p.known) _state.update { it.copy(params = it.params + (p.id to p.value)) }
                paramReplies.tryEmit(p)
            }
            GloveProtocol.TEST_RESULT -> GloveProtocol.parseTestResult(m.payload)?.let { _testReplies.tryEmit(it) }
        }
    }

    private fun onStatus(status: GloveStatus) {
        val late = nowMs() - thermalAt > THERMAL_LATE_MS
        if (late) _thermal.value = null
        if (nowMs() - distanceAt > DISTANCE_LATE_MS || status.has(GloveStatus.ERR_TOF)) _distance.value = null
        _state.update { it.copy(open = true, glove = status, thermalLate = late) }
        askForMissing(status)
    }

    private fun onHeartbeat(board: CameraBoard) {
        _signal.value = signals.heard(board.rssiDbm, nowMs())
        // Without the sensor board the last status is out of date: don't keep showing it.
        _state.update { it.copy(open = true, camera = board, glove = it.glove.takeIf { board.sensorBoardAlive }) }
        if (!board.sensorBoardAlive) {
            clearImages()
            thermalAt = nowMs()     // once it is back, its thermal camera gets the same time as after connecting
        }
    }

    private fun clearImages() {
        _thermal.value = null
        _distance.value = null
    }

    /**
     * Asks for the images and the settings. The glove forgets the image request when the link drops, and messages can
     * get lost, so this repeats until its status shows both arrived. The distances are only for the screen and
     * for the side of something [veryHot]: otherwise they would keep both radios busy for nothing. The thermal images also
     * make the alert history.
     */
    private fun askForMissing(status: GloveStatus) {
        val streams = if (veryHot || _distance.subscriptionCount.value > 0) GloveStatus.STREAM_THERMAL or GloveStatus.STREAM_TOF else GloveStatus.STREAM_THERMAL
        if (streams == askedStreams && nowMs() - askedAt < ASK_MS) return
        askedStreams = streams
        askedAt = nowMs()
        if (status.streams != streams) send(GloveProtocol.STREAM_CTRL, byteArrayOf(streams.toByte()))
        val known = _state.value.params
        if (known.isEmpty()) send(GloveProtocol.PARAM_GET, byteArrayOf(GloveProtocol.P_ALL.toByte()))
        else NEEDED_PARAMS.filter { it !in known }.forEach { send(GloveProtocol.PARAM_GET, byteArrayOf(it.toByte())) }
    }

    /**
     * Turns [Feature]s on and off; the others stay as they are. There is no reply message, so the glove's
     * status confirms it: sent up to 3 times, 500 ms apart. False when the glove did not take it.
     */
    suspend fun setFeatures(on: Int = 0, off: Int = 0): Boolean {
        if (_state.value.incompatible) return false
        val now = _wantedFeatures.value ?: _state.value.glove?.features ?: return false
        val mask = now and off.inv() or on
        _wantedFeatures.value = mask
        try {
            repeat(MODE_TRIES) {
                if (!send(GloveProtocol.MODE_SET, byteArrayOf(mask.toByte()))) return false
                val settled = withTimeoutOrNull(MODE_WAIT_MS) {
                    // A newer tap replaces this one and reports its own result.
                    combine(_state, _wantedFeatures) { s, w -> s.glove?.features == mask || w != mask }.first { it }
                }
                if (settled != null) return _state.value.open
            }
            return false
        } finally {
            _wantedFeatures.compareAndSet(mask, null)
        }
    }

    /**
     * Changes one setting; [change] gets the current value. The glove answers with the value it now
     * uses. Sent up to 5 times, 300 ms apart. False when the glove did not take it.
     */
    suspend fun setParam(id: Int, change: (Int) -> Int): Boolean = paramLock.withLock {
        val value = change(_state.value.params[id] ?: return false)
        repeat(PARAM_TRIES) {
            var sent = true
            val reply = withTimeoutOrNull(PARAM_WAIT_MS) {
                paramReplies.onSubscription { sent = send(GloveProtocol.PARAM_SET, GloveProtocol.paramSet(id, value)) }
                    // On a weak link the answer to an earlier change of the same setting may come only now.
                    .first { !sent || it.id == id && (it.result != GloveProtocol.RES_OK || it.value == value) }
            }
            if (!sent) return false
            if (reply != null) return reply.accepted
        }
        false
    }

    /** Buzzes the motors one after another. Sent only once, so it can't start twice. */
    suspend fun testMotors(): Boolean {
        val reply = withTimeoutOrNull(TEST_WAIT_MS) {
            testReplies.onSubscription { startTest(GloveProtocol.TEST_MOTOR_SEQUENCE) }.first { it.item == GloveProtocol.TEST_MOTOR_SEQUENCE }
        }
        return reply != null && reply.verdict != GloveProtocol.VERDICT_REJECTED
    }

    /** The results arrive in [testReplies]. False when not connected. The third byte is 0: motors buzz with the strength that is set. */
    fun startTest(item: Int, arg: Int = 0, ms: Int = 0): Boolean =
        !_state.value.incompatible && send(GloveProtocol.TEST_RUN, byteArrayOf(item.toByte(), arg.toByte(), 0, 0, ms.toByte(), (ms shr 8).toByte()))

    /** One result of the sharp-object recognition. False when the glove can't take it now. */
    fun sendVision(result: ByteArray): Boolean =
        !_state.value.incompatible && _state.value.camera != null && send(GloveProtocol.VISION_RESULT, result)

    private fun nowMs() = System.nanoTime() / 1_000_000

    private fun send(type: Int, payload: ByteArray): Boolean =
        socket?.send(GloveProtocol.encode(type, seq.getAndIncrement() and 0xFF, payload).toByteString()) ?: false

    companion object {
        const val CONTROL_PORT = 81
        private const val MODE_WAIT_MS = 500L
        private const val MODE_TRIES = 3
        private const val PARAM_WAIT_MS = 300L
        private const val PARAM_TRIES = 5
        private const val TEST_WAIT_MS = 1_500L
        private const val ASK_MS = 500L
        const val THERMAL_LATE_MS = 2_000L
        private const val DISTANCE_LATE_MS = 1_000L
        /** The settings the app shows; nothing is shown before all of them are known. */
        val NEEDED_PARAMS = listOf(
            GloveProtocol.P_HOT_WARN, GloveProtocol.P_HOT_STRONG, GloveProtocol.P_COLD, GloveProtocol.P_NEAR,
            GloveProtocol.P_MOTOR_MASK, GloveProtocol.P_MOTOR_MAX, GloveProtocol.P_BUZZER,
        )
    }
}
