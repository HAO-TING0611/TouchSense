package edu.saihs.touchsense.link

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.core.content.edit
import edu.saihs.touchsense.R
import edu.saihs.touchsense.data.AlertDao
import edu.saihs.touchsense.data.AlertEntity
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.SharpState
import edu.saihs.touchsense.model.SharpStatus
import edu.saihs.touchsense.model.Side
import edu.saihs.touchsense.vision.SharpModel
import edu.saihs.touchsense.vision.SharpVision
import edu.saihs.touchsense.vision.VisionState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.SocketFactory
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ConnectionState {
    /** No glove chosen yet: show the connect screen. */
    data object NoDevice : ConnectionState
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
}

/** How to reach the glove. */
sealed interface SavedDevice {
    val name: String
    val address: String

    /** This app joins the glove's own hotspot. A name ending in "-" matches any glove that starts with it. */
    data class Hotspot(val ssid: String, val password: String) : SavedDevice {
        override val name get() = ssid.trimEnd('-')
        /** The glove's fixed address on its own hotspot. */
        override val address get() = "192.168.4.1"
    }

    /** The glove is on the phone's hotspot, or on the same Wi-Fi: connect to its address. */
    data class Address(val host: String) : SavedDevice {
        override val name get() = "TouchSense"
        override val address get() = host
    }
}

/** Why there are no readings, when the app knows the reason. */
enum class LinkProblem(@param:StringRes val textRes: Int) {
    HOTSPOT_NOT_JOINED(R.string.problem_hotspot),
    NO_PERMISSION(R.string.problem_permission),
    INCOMPATIBLE(R.string.problem_incompatible),
    NO_SENSOR_BOARD(R.string.fault_board),
    LOW_BATTERY(R.string.fault_thermal_off_text),
    NO_THERMAL(R.string.fault_thermal_text),
}

/** Result of asking for one live thermal frame. */
sealed interface LiveFrame {
    data object NotConnected : LiveFrame
    data object Failed : LiveFrame
    class Ok(val heat: Heat) : LiveFrame { val frame get() = heat.frame }
}

/**
 * App-wide owner of the link to the glove: remembers how to reach it, keeps it connected,
 * and sends commands. Also gives access to the stored alert history.
 */
class DeviceRepository(context: Context, private val alertDao: AlertDao, private val scope: CoroutineScope) {
    private val context = context.applicationContext
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val glove = GloveLink()
    private val wifi = GloveWifi(context)
    private val vision = SharpVision({ SharpModel(this.context.assets) }, glove::sendVision)

    private val _device = MutableStateFlow(loadDevice())
    val device: StateFlow<SavedDevice?> = _device.asStateFlow()

    private val stopReason = MutableStateFlow<LinkProblem?>(null)
    val problem: StateFlow<LinkProblem?> = combine(stopReason, glove.state) { reason, link ->
        when {
            reason != null -> reason
            link.incompatible -> LinkProblem.INCOMPATIBLE
            link.camera?.sensorBoardAlive == false -> LinkProblem.NO_SENSOR_BOARD
            link.thermalOff -> LinkProblem.LOW_BATTERY
            link.thermalBroken -> LinkProblem.NO_THERMAL
            else -> null
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    // The glove has two heat levels. The third one, critical, is only used by this app.
    private val levels = context.getSharedPreferences("levels", Context.MODE_PRIVATE)
    private val criticalC = MutableStateFlow(levels.getFloat(KEY_CRITICAL, DEFAULT_CRITICAL_C))

    private val home = context.getSharedPreferences("home", Context.MODE_PRIVATE)
    private val _showPicture = MutableStateFlow(home.getBoolean(KEY_PICTURE, true))
    /** Whether Home shows the camera's picture; a setting of this phone. */
    val showPicture: StateFlow<Boolean> = _showPicture.asStateFlow()

    fun setShowPicture(on: Boolean) {
        home.edit { putBoolean(KEY_PICTURE, on) }
        _showPicture.value = on
    }

    /** Live readings; null until the glove has sent its state, its settings and a first thermal image. */
    val status: StateFlow<DeviceStatus?> = combine(glove.state, glove.thermal, criticalC, ::toStatus)
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The motors that are switched on (Motor masks). Without a link as the glove told last, so that the app still draws the right glove. */
    val motors: StateFlow<Int> = glove.state.mapNotNull { it.params[GloveProtocol.P_MOTOR_MASK] }.distinctUntilChanged()
        .onEach { home.edit { putInt(KEY_MOTORS, it) } }
        .stateIn(scope, SharingStarted.Eagerly, home.getInt(KEY_MOTORS, Motor.SIX))

    /** The functions switched on, null when unknown; a tap shows at once, before the glove confirms it. */
    val functions: StateFlow<Set<GloveFunction>?> = combine(glove.state, glove.wantedFeatures) { link, wanted ->
        (wanted ?: link.glove?.features)?.let { on -> GloveFunction.entries.filter { on and it.feature != 0 }.toSet() }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** The ones that were switched here, but whose new position the glove has not confirmed yet. */
    val pendingFunctions: StateFlow<Set<GloveFunction>> = combine(glove.state, glove.wantedFeatures) { link, wanted ->
        pending(link.glove?.features, wanted)
    }.stateIn(scope, SharingStarted.Eagerly, emptySet())

    val distance: StateFlow<Distance?> = glove.distance

    /** How good the link is; null without one, or when the glove doesn't tell. */
    val signal: StateFlow<Signal?> = glove.signal

    /** What was known when the link broke last. */
    val lastLink: StateFlow<LastLink?> = glove.last

    /** The signal in each of the last [seconds], the oldest first; null where there was no link. */
    fun signalTrace(seconds: Int): List<Int?> = glove.signalTrace(seconds)

    /** How often the link broke in the last ten minutes. */
    fun drops(): Int = glove.drops()

    /** The newest thermal image; null without one. */
    val thermal: StateFlow<Heat?> = glove.thermal

    /** The screens that show the camera's pictures: how often each wants things recognised in them (ms), null = never. */
    private val videoViewers = MutableStateFlow(emptyList<Long?>())

    /**
     * The camera's pictures as they arrive, for a screen that shows them. The glove serves one video connection,
     * so they come from the one the recognition uses; while something collects this, that connection stays
     * open also when the sharp-object switch is off.
     */
    val video: Flow<SharpVision.Picture> = vision.pictures.forScreen(null)

    /**
     * The pictures together with what was recognised in them. Sharp objects are looked for all the time anyway; with
     * only grasp assistance on, the recognition runs while a screen shows the pictures, once every [everyMs].
     */
    fun views(everyMs: Long): Flow<SharpVision.View> = vision.views.forScreen(everyMs)

    private fun <T> SharedFlow<T>.forScreen(everyMs: Long?): Flow<T> =
        onSubscription { videoViewers.update { it + everyMs } }.onCompletion { videoViewers.update { it - everyMs } }

    /** The glove's limit for warning about a sharp object, 0-1. */
    val sharpLimit: Float get() = (glove.state.value.params[GloveProtocol.P_VISION_MIN] ?: 128) / 255f

    /** The sharp-object recognition; null when it is off or its switch is unknown. */
    val sharp: StateFlow<SharpStatus?> = combine(glove.state, functions, vision.state) { link, on, seen ->
        val g = link.glove
        if (g == null || on?.contains(GloveFunction.SHARP) != true) return@combine null
        if (link.cameraOff) return@combine SharpStatus(SharpState.LOW_BATTERY)
        when (seen.step) {
            VisionState.Step.BROKEN -> SharpStatus(SharpState.BROKEN)
            VisionState.Step.STARTING -> SharpStatus(SharpState.STARTING)
            VisionState.Step.NO_VIDEO -> SharpStatus(SharpState.NO_VIDEO)
            VisionState.Step.TOO_DARK -> SharpStatus(SharpState.TOO_DARK)
            // Only the glove knows whether the results arrive in time. Too late for its warning, they are still right for the screen.
            VisionState.Step.WATCHING -> SharpStatus(if (g.has(GloveStatus.ERR_VISION_STALE)) SharpState.LATE else SharpState.WATCHING, seen.seen)
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val trying = MutableStateFlow(false)
    val connection: StateFlow<ConnectionState> = combine(_device, trying, glove.state) { device, trying, link ->
        when {
            device == null -> ConnectionState.NoDevice
            link.open -> ConnectionState.Connected
            trying -> ConnectionState.Connecting
            else -> ConnectionState.Disconnected
        }
    }.stateIn(scope, SharingStarted.Eagerly, if (_device.value == null) ConnectionState.NoDevice else ConnectionState.Disconnected)

    private val _userDisconnected = MutableStateFlow(prefs.getBoolean(KEY_PAUSED, false))
    /** True after the user tapped Disconnect: no auto-reconnect until they tap Connect. */
    val userDisconnected: StateFlow<Boolean> = _userDisconnected.asStateFlow()

    private var linkJob: Job? = null

    /** Choose a glove (from the connect screen) and start keeping it connected. */
    fun select(device: SavedDevice) {
        prefs.edit {
            clear()
            when (device) {
                is SavedDevice.Hotspot -> { putString(KEY_SSID, device.ssid); putString(KEY_PASSWORD, device.password) }
                is SavedDevice.Address -> putString(KEY_HOST, device.host)
            }
        }
        stop()
        glove.forgetSignal()
        _userDisconnected.value = false
        _device.value = device
        start()
    }

    /** User asked to connect: clears a previous Disconnect and starts again. */
    fun connect() {
        if (_userDisconnected.value) {
            prefs.edit { putBoolean(KEY_PAUSED, false) }
            _userDisconnected.value = false
        }
        start()
    }

    /** User asked to disconnect: drop the link and stay offline (also across app restarts). */
    fun disconnect() {
        prefs.edit { putBoolean(KEY_PAUSED, true) }
        _userDisconnected.value = true
        stop()
    }

    /** Back to the connect screen to choose another glove or another way to connect. */
    fun forget() {
        stop()
        glove.forgetSignal()
        prefs.edit { clear() }
        _userDisconnected.value = false
        _device.value = null
    }

    /** Connects and keeps reconnecting to the saved glove. Safe to call repeatedly; no-op after Disconnect. */
    @Synchronized
    fun start() {
        val device = _device.value ?: return
        if (_userDisconnected.value || linkJob?.isActive == true) return
        if (!hasLocalNetworkPermission(context)) {
            stopReason.value = LinkProblem.NO_PERMISSION
            return
        }
        stopReason.value = null
        trying.value = true
        val previous = linkJob
        linkJob = scope.launch {
            previous?.join()   // a cancelled session clears the shared state as it ends
            when (device) {
                is SavedDevice.Address -> talk(device.host)
                is SavedDevice.Hotspot -> {
                    runOnHotspot(device)
                    // Asking again would keep opening Android's dialog, so wait for the user instead.
                    stopReason.value = LinkProblem.HOTSPOT_NOT_JOINED
                    trying.value = false
                }
            }
        }
    }

    /** Returns when the glove's hotspot cannot be joined. After losing it (glove restarted), tries to join again. */
    private suspend fun runOnHotspot(device: SavedDevice.Hotspot) {
        do {
            var joined = false
            wifi.join(device.ssid, device.password).collectLatest { network ->
                if (network != null) {
                    joined = true
                    talk(device.address, network.socketFactory)
                }
            }
        } while (joined)
    }

    /**
     * Both connections to the glove: control all the time, video only while the glove wants sharp objects recognized
     * or a screen shows the pictures.
     */
    private suspend fun talk(host: String, sockets: SocketFactory? = null) = coroutineScope {
        // While the link is down the switches are unknown: keep the model loaded, the link may be back in a second.
        val features = glove.state.mapNotNull { link -> link.glove?.let { if (link.cameraOff) NO_CAMERA else it.features } }.distinctUntilChanged()
        launch {
            features.combine(videoViewers) { on, viewers ->
                when {
                    on == NO_CAMERA -> Video.OFF
                    on and Feature.SHARP != 0 -> Video.RECOGNIZE
                    // Also for a screen that wants no names: changing over would interrupt the video.
                    on and Feature.GRASP != 0 && viewers.isNotEmpty() -> Video.RECOGNIZE
                    viewers.isNotEmpty() -> Video.SHOW
                    else -> Video.OFF
                }
            }.distinctUntilChanged().collectLatest { video ->
                if (video == Video.RECOGNIZE) {
                    vision.run(
                        host, sockets = sockets,
                        report = { (glove.state.value.glove?.features ?: 0) and Feature.SHARP != 0 },
                        everyMs = { videoViewers.value.filterNotNull().minOrNull() ?: 1_000 },
                    ) { sharpLimit }
                    // This phone can't run the model, but it can still show the pictures.
                    videoViewers.map { it.isNotEmpty() }.distinctUntilChanged().collectLatest { if (it) vision.relay(host, sockets = sockets) }
                } else if (video == Video.SHOW) vision.relay(host, sockets = sockets)
            }
        }
        launch {
            features.combine(vision.state) { on, seen -> on != NO_CAMERA && on and Feature.SHARP != 0 && seen.step != VisionState.Step.BROKEN }
                .distinctUntilChanged().collectLatest { if (it) stayAwake() }
        }
        glove.run(host, sockets = sockets)
    }

    /** The phone is in a pocket with its screen off while the glove is worn; the recognition of sharp objects must go on. */
    @SuppressLint("WakelockTimeout")   // it ends with the recognition, however long the glove is worn
    private suspend fun stayAwake() {
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TouchSense:vision")
        lock.acquire()
        try { awaitCancellation() } finally { lock.release() }
    }

    @Synchronized
    private fun stop() {
        linkJob?.cancel()
        trying.value = false
        stopReason.value = null
    }

    private fun toStatus(link: LinkState, heat: Heat?, criticalC: Float): DeviceStatus? {
        val g = link.glove ?: return null
        val p = link.params
        if (!p.keys.containsAll(GloveLink.NEEDED_PARAMS)) return null
        if (heat == null && !link.thermalBroken && !link.thermalOff) return null
        val caution = p.getValue(GloveProtocol.P_HOT_WARN)
        val warning = p.getValue(GloveProtocol.P_HOT_STRONG)
        val (hotLeft, hotRight) = heat?.hotPixels(caution) ?: (0 to 0)
        return DeviceStatus(
            batteryPercent = g.batteryPercent,
            charging = g.charging,
            sensorOk = heat != null && !link.thermalBroken && !link.thermalOff,
            thermalOff = link.thermalOff,
            distanceOk = !g.has(GloveStatus.ERR_TOF),
            cameraOk = link.camera?.cameraOk == true,
            cameraOff = link.cameraOff,
            displayOk = !g.has(GloveStatus.ERR_OLED),
            fuelGaugeOk = !g.has(GloveStatus.ERR_FUEL_GAUGE),
            pattern = g.pattern,
            vibrating = g.pattern == GloveStatus.PAT_DANGER,
            peakLeftC = (heat?.peakLeft ?: 0) / 100f,
            peakRightC = (heat?.peakRight ?: 0) / 100f,
            coldestC = (heat?.cold ?: 0) / 100f,
            triggerC = caution / 100f,
            warningC = warning / 100f,
            criticalC = maxOf(criticalC, warning / 100f + 1),
            coldC = p.getValue(GloveProtocol.P_COLD) / 100f,
            hotLeft = hotLeft,
            hotRight = hotRight,
            nearCm = (p.getValue(GloveProtocol.P_NEAR) / 10f).roundToInt(),
            motors = p.getValue(GloveProtocol.P_MOTOR_MASK),
            motorStrength = p.getValue(GloveProtocol.P_MOTOR_MAX),
            buzzer = p.getValue(GloveProtocol.P_BUZZER) != 0,
            sensorFirmware = g.firmware,
            cameraFirmware = link.camera?.firmware,
            cameraFps = link.camera?.fps ?: 0,
        )
    }

    // ---- Commands (return false if not connected or the glove did not take it) ----

    suspend fun setFunction(function: GloveFunction, on: Boolean): Boolean =
        if (on) glove.setFeatures(on = function.feature) else glove.setFeatures(off = function.feature)

    suspend fun setLevels(cautionC: Float, warningC: Float, criticalC: Float, coldC: Float): Boolean {
        val caution = (cautionC * 100).roundToInt()
        val warning = (warningC * 100).roundToInt()
        val current = glove.state.value.params[GloveProtocol.P_HOT_WARN] ?: return false
        // The glove refuses caution >= warning, also for the moment between the two messages.
        val order = listOf(GloveProtocol.P_HOT_WARN to caution, GloveProtocol.P_HOT_STRONG to warning)
            .let { if (warning > current) it.reversed() else it }
        val cold = GloveProtocol.P_COLD to (coldC * 100).roundToInt()
        for ((id, value) in order + cold) {
            if (glove.state.value.params[id] != value && !glove.setParam(id) { value }) return false
        }
        levels.edit { putFloat(KEY_CRITICAL, criticalC) }
        this.criticalC.value = criticalC
        return true
    }

    /** Switches [motors] (Motor masks) on or off. The glove refuses to switch the last one off. */
    suspend fun setMotorsEnabled(motors: Int, enabled: Boolean): Boolean =
        glove.setParam(GloveProtocol.P_MOTOR_MASK) { if (enabled) it or motors else it and motors.inv() }

    suspend fun setMotorStrength(value: Int): Boolean = glove.setParam(GloveProtocol.P_MOTOR_MAX) { value }

    suspend fun setBuzzer(on: Boolean): Boolean = glove.setParam(GloveProtocol.P_BUZZER) { if (on) 1 else 0 }

    suspend fun setNearDistance(cm: Int): Boolean = glove.setParam(GloveProtocol.P_NEAR) { cm * 10 }

    suspend fun testMotors(): Boolean = glove.testMotors()

    /** Buzzes one motor for a second, also one that is switched off; what happened arrives in [testResults]. */
    fun startMotorTest(motor: Motor): Boolean = glove.startTest(GloveProtocol.TEST_MOTOR, motor.bit + 1, MOTOR_TEST_MS)

    /** Checks every part of the glove; the results arrive in [testResults]. */
    fun startHardwareCheck(): Boolean = glove.startTest(GloveProtocol.TEST_ALL)

    val testResults: SharedFlow<GloveProtocol.TestResult> = glove.testReplies

    private var lastFrame: Heat? = null

    /** Waits for the next thermal frame, for the sensor view. */
    suspend fun liveFrame(): LiveFrame {
        if (!glove.state.value.open) return LiveFrame.NotConnected
        val heat = withTimeoutOrNull(FRAME_WAIT_MS) { glove.thermal.first { it != null && it !== lastFrame } } ?: return LiveFrame.Failed
        lastFrame = heat
        return LiveFrame.Ok(heat)
    }

    // ---- Alert history ----

    private val _newAlerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    /** Alerts as they happen (for notifications). History is in [alerts]. */
    val newAlerts: SharedFlow<Alert> = _newAlerts

    init {
        scope.launch {
            val tracker = AlertTracker()
            glove.reports.collect { report ->
                when (report) {
                    is GloveLink.Report.Sharp -> if (tracker.onSharp(report.alert, SystemClock.elapsedRealtime())) save(report.alert)
                    is GloveLink.Report.Alert -> tracker.onAlert(report.alert)
                    is GloveLink.Report.Frame -> {
                        val p = glove.state.value.params
                        val caution = p[GloveProtocol.P_HOT_WARN] ?: return@collect
                        val cold = p[GloveProtocol.P_COLD] ?: return@collect
                        tracker.onFrame(report.heat, caution, (criticalC.value * 100).roundToInt(), cold).forEach { save(it) }
                    }
                    GloveLink.Report.Closed -> tracker.clear()
                }
            }
        }
    }

    private suspend fun save(alert: GloveProtocol.SharpAlert) = save(
        AlertEntity(
            deviceAlertId = 0,
            severity = Severity.SHARP.code,
            side = Side.BOTH.bits,
            maxTempCenti = 0,
            timestampMillis = System.currentTimeMillis(),
            hazard = alert.hazard?.code,
            distanceMm = alert.distanceMm,
        ),
    )

    private suspend fun save(found: AlertTracker.Found) {
        val bytes = ByteBuffer.allocate(Heat.PIXELS * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(found.heat.frame)
        save(AlertEntity(
            deviceAlertId = 0,   // the glove does not number its alerts
            severity = found.severity.code,
            side = found.side.bits,
            maxTempCenti = found.temp,
            timestampMillis = System.currentTimeMillis(),
            snapshot = bytes.array(),
        ))
    }

    private suspend fun save(entity: AlertEntity) {
        _newAlerts.tryEmit(entity.copy(id = alertDao.insert(entity)).toAlert())
    }

    val alerts: Flow<List<Alert>> = alertDao.observeAll().map { list -> list.map { it.toAlert() } }

    private val _seenAlert = MutableStateFlow(home.getLong(KEY_SEEN, 0))
    /** The newest alert that the user has looked at. Those with a higher id are new; ids are never used twice. */
    val seenAlert: StateFlow<Long> = _seenAlert.asStateFlow()

    fun setAlertSeen(id: Long) {
        if (id <= _seenAlert.value) return
        home.edit { putLong(KEY_SEEN, id) }
        _seenAlert.value = id
    }

    fun alert(id: Long): Flow<Alert?> = alertDao.observe(id).map { it?.toAlert() }

    suspend fun clearHistory() = alertDao.clear()

    /** Deletes one alert; returns it so the UI can offer Undo. */
    suspend fun deleteAlert(id: Long): AlertEntity? = alertDao.get(id)?.also { alertDao.delete(id) }

    suspend fun restoreAlert(alert: AlertEntity) {
        alertDao.insert(alert)   // keeps its id, so it lands back in place
    }

    private fun loadDevice(): SavedDevice? {
        prefs.getString(KEY_HOST, null)?.let { return SavedDevice.Address(it) }
        val ssid = prefs.getString(KEY_SSID, null) ?: return null
        return SavedDevice.Hotspot(ssid, prefs.getString(KEY_PASSWORD, null).orEmpty())
    }

    /** What the video connection is used for. */
    private enum class Video { OFF, SHOW, RECOGNIZE }

    companion object {
        private const val MOTOR_TEST_MS = 1_000
        private const val KEY_SSID = "ssid"
        private const val KEY_PASSWORD = "password"
        private const val KEY_HOST = "host"
        private const val KEY_PAUSED = "user_disconnected"
        private const val KEY_CRITICAL = "critical_c"
        private const val KEY_PICTURE = "show_picture"
        private const val KEY_SEEN = "seen_alert"
        private const val KEY_MOTORS = "motors"
        private const val DEFAULT_CRITICAL_C = 90f
        private const val FRAME_WAIT_MS = 2_000L
        /** Instead of the feature bits: the glove switched its camera off to save the battery. */
        private const val NO_CAMERA = -1

        /** The functions whose switch stands differently in [wanted] than in what the glove [confirmed]. */
        internal fun pending(confirmed: Int?, wanted: Int?): Set<GloveFunction> =
            if (confirmed == null || wanted == null) emptySet() else GloveFunction.entries.filter { confirmed xor wanted and it.feature != 0 }.toSet()

        private val GloveFunction.feature get() = when (this) {
            GloveFunction.TEMPERATURE -> Feature.THERMAL
            GloveFunction.GRASP -> Feature.GRASP
            GloveFunction.SHARP -> Feature.SHARP
        }

        /** Android 17 asks the user before an app may reach devices on the local network. */
        fun hasLocalNetworkPermission(context: Context) = Build.VERSION.SDK_INT < 37 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }
}
