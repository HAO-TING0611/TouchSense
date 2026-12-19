package edu.saihs.touchsense.ble

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import edu.saihs.touchsense.data.AlertDao
import edu.saihs.touchsense.data.AlertEntity
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Side
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlin.math.min

sealed interface ConnectionState {
    /** No device chosen yet: show the connect screen. */
    data object NoDevice : ConnectionState
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
}

data class SavedDevice(val address: String, val name: String)

/** Result of asking for the latest thermal frame (developer sensor view). */
sealed interface LiveFrame {
    data object NotConnected : LiveFrame
    /** The Touch Sensor is not on the phone's hotspot yet (frames come over Wi-Fi). */
    data object NoWifi : LiveFrame
    data object NoPermission : LiveFrame
    data object Failed : LiveFrame
    /** 32x24 frame in °C x100, row-major. */
    class Ok(val frame: ShortArray) : LiveFrame
}

/**
 * App-wide owner of the TouchSense link: remembers the chosen device, keeps it
 * connected (with backoff), turns notifications into [status] and stored alerts,
 * and sends commands.
 */
class DeviceRepository(
    context: Context,
    private val ble: BleClient,
    private val alertDao: AlertDao,
    private val scope: CoroutineScope,
    private val snapshots: SnapshotClient,
) {
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)

    private val _device = MutableStateFlow(loadDevice())
    val device: StateFlow<SavedDevice?> = _device.asStateFlow()

    private val _connection = MutableStateFlow<ConnectionState>(
        if (_device.value == null) ConnectionState.NoDevice else ConnectionState.Disconnected,
    )
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _status = MutableStateFlow<DeviceStatus?>(null)
    val status: StateFlow<DeviceStatus?> = _status.asStateFlow()

    private val _info = MutableStateFlow<BleProtocol.DeviceInfo?>(null)
    /** Firmware version and the hotspot name saved on the device (re-read after Wi-Fi changes). */
    val info: StateFlow<BleProtocol.DeviceInfo?> = _info.asStateFlow()

    private val _newAlerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    /** Alerts as they arrive (for notifications). History is in [alerts]. */
    val newAlerts: SharedFlow<Alert> = _newAlerts

    val alerts: Flow<List<Alert>> = alertDao.observeAll().map { list -> list.map { it.toAlert() } }
    fun alert(id: Long): Flow<Alert?> = alertDao.observe(id).map { it?.toAlert() }

    private val _userDisconnected = MutableStateFlow(prefs.getBoolean(KEY_PAUSED, false))
    /** True after the user tapped Disconnect: no auto-reconnect until they tap Connect. */
    val userDisconnected: StateFlow<Boolean> = _userDisconnected.asStateFlow()

    private var linkJob: Job? = null

    /** Alerts from this connection whose snapshot is still on the device: row id -> device alert id. */
    private val pendingSnapshots = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val fetchMutex = kotlinx.coroutines.sync.Mutex()

    init {
        scope.launch { ble.events.collect(::onEvent) }
    }

    fun scan() = ble.scan()

    val isBluetoothOn get() = ble.isBluetoothOn

    /** Choose a device (from the connect screen) and start keeping it connected. */
    fun select(address: String, name: String) {
        prefs.edit { putString(KEY_ADDRESS, address); putString(KEY_NAME, name); putBoolean(KEY_PAUSED, false) }
        _userDisconnected.value = false
        _device.value = SavedDevice(address, name)
        _connection.value = ConnectionState.Disconnected
        start()
    }

    /** User asked to connect: clears a previous Disconnect and starts reconnecting. */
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
        linkJob?.cancel()
        ble.disconnect()
        _status.value = null
        _info.value = null
        if (_device.value != null) _connection.value = ConnectionState.Disconnected
    }

    fun forget() {
        linkJob?.cancel()
        ble.disconnect()
        prefs.edit { clear() }
        _device.value = null
        _status.value = null
        _info.value = null
        _connection.value = ConnectionState.NoDevice
    }

    /** Connect (and keep reconnecting) to the saved device. Safe to call repeatedly; no-op after Disconnect. */
    fun start() {
        val dev = _device.value ?: return
        if (_userDisconnected.value) return
        if (linkJob?.isActive == true || _connection.value == ConnectionState.Connected) return
        linkJob = scope.launch {
            var backoff = 1_000L
            while (true) {
                if (!ble.isBluetoothOn) {
                    _connection.value = ConnectionState.Disconnected
                    delay(3_000)
                    continue
                }
                _connection.value = ConnectionState.Connecting
                if (ble.connect(dev.address)) return@launch   // Ready event finishes setup
                _connection.value = ConnectionState.Disconnected
                delay(backoff)
                backoff = min(backoff * 2, 30_000L)
            }
        }
    }

    private suspend fun onEvent(event: BleClient.Event) {
        when (event) {
            BleClient.Event.Ready -> {
                if (_userDisconnected.value) {   // Disconnect tapped while connecting
                    ble.disconnect()
                    return
                }
                pendingSnapshots.clear()   // device alert ids restart when it reboots
                _connection.value = ConnectionState.Connected
                ble.write(BleProtocol.CONTROL, BleProtocol.timeSync(System.currentTimeMillis() / 1000))
                ble.read(BleProtocol.STATUS)?.let { BleProtocol.parseStatus(it) }?.let { _status.value = it }
                refreshInfo()
            }
            is BleClient.Event.Disconnected -> {
                _status.value = null
                _info.value = null
                if (_device.value != null) {
                    _connection.value = ConnectionState.Disconnected
                    start()
                }
            }
            is BleClient.Event.Notification -> when (event.uuid) {
                BleProtocol.STATUS -> BleProtocol.parseStatus(event.value)?.let { st ->
                    val wifiJoined = st.wifiState == edu.saihs.touchsense.model.WifiState.CONNECTED &&
                        _status.value?.wifiState != edu.saihs.touchsense.model.WifiState.CONNECTED
                    _status.value = st
                    if (wifiJoined) {   // the device just got an IP: read it, then fetch waiting snapshots
                        refreshInfo()
                        fetchPendingSnapshots()
                    }
                }
                BleProtocol.ALERT -> BleProtocol.parseAlert(event.value)?.let { storeAlert(it) }
            }
        }
    }

    private suspend fun storeAlert(p: BleProtocol.AlertPacket) {
        // Trust the device clock only if it was synced; otherwise "now" is close enough.
        val ts = if (p.epochSec > 0) p.epochSec * 1000 else System.currentTimeMillis()
        val entity = AlertEntity(
            deviceAlertId = p.alertId,
            severity = p.severity.code,
            side = p.side.bits,
            maxTempCenti = (p.maxTempC * 100).toInt(),
            timestampMillis = ts,
        )
        val id = alertDao.insert(entity)
        pendingSnapshots[id] = p.alertId
        scope.launch { fetchPendingSnapshots() }
        Log.i(TAG, "Alert #${p.alertId} ${p.severity} ${p.side} ${p.maxTempC}°C")
        _newAlerts.tryEmit(entity.copy(id = id).toAlert())
    }

    // ---- Commands (return false if not connected or the write failed) ----

    suspend fun setTrigger(celsius: Float) = ble.write(BleProtocol.CONTROL, BleProtocol.setTrigger(celsius))
    suspend fun setMotorEnabled(side: Side, enabled: Boolean) =
        ble.write(BleProtocol.CONTROL, BleProtocol.setMotor(side, enabled))
    suspend fun setWifi(ssid: String, password: String) =
        ble.write(BleProtocol.CONTROL, BleProtocol.setWifi(ssid, password)).also { if (it) refreshInfo() }
    suspend fun clearWifi() = ble.write(BleProtocol.CONTROL, BleProtocol.clearWifi()).also { if (it) refreshInfo() }

    /** Downloads snapshots for this connection's alerts over Wi-Fi (no-op until the device is on the hotspot). */
    private suspend fun fetchPendingSnapshots() = fetchMutex.withLock {
        val ip = _info.value?.ip ?: return@withLock
        if (pendingSnapshots.isEmpty()) return@withLock
        if (!snapshots.hasPermission()) {
            Log.i(TAG, "No local network permission; snapshots wait")
            return@withLock
        }
        for ((rowId, deviceId) in pendingSnapshots.entries.toList()) {
            var result: SnapshotClient.Result = SnapshotClient.Result.Failed
            for (attempt in 0 until 3) {
                result = snapshots.snapshot(ip, deviceId)
                if (result !is SnapshotClient.Result.Failed) break
                delay(1_000)
            }
            when (result) {
                is SnapshotClient.Result.Ok -> {
                    alertDao.setSnapshot(rowId, result.bytes)
                    pendingSnapshots.remove(rowId)
                    Log.i(TAG, "Snapshot for alert #$deviceId saved")
                }
                SnapshotClient.Result.Gone -> pendingSnapshots.remove(rowId)
                SnapshotClient.Result.Failed -> Unit   // keep; retried on the next alert / Wi-Fi change
            }
        }
    }

    /** Fetches the latest thermal frame over Wi-Fi. */
    suspend fun liveFrame(): LiveFrame {
        if (_connection.value != ConnectionState.Connected) return LiveFrame.NotConnected
        val ip = _info.value?.ip
        if (ip == null || _status.value?.wifiState != edu.saihs.touchsense.model.WifiState.CONNECTED) return LiveFrame.NoWifi
        if (!snapshots.hasPermission()) return LiveFrame.NoPermission
        val r = snapshots.liveFrame(ip) as? SnapshotClient.Result.Ok ?: return LiveFrame.Failed
        val frame = ShortArray(r.bytes.size / 2)
        java.nio.ByteBuffer.wrap(r.bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(frame)
        return LiveFrame.Ok(frame)
    }

    /** Called when the local network permission was just granted. */
    fun retrySnapshots() {
        scope.launch { fetchPendingSnapshots() }
    }

    private suspend fun refreshInfo() {
        ble.read(BleProtocol.INFO)?.let { _info.value = BleProtocol.parseInfo(it) }
    }
    suspend fun selfTest() = ble.write(BleProtocol.CONTROL, BleProtocol.selfTest())
    suspend fun setLevels(cautionC: Float, warningC: Float, criticalC: Float) =
        ble.write(BleProtocol.CONTROL, BleProtocol.setLevels(cautionC, warningC, criticalC))

    suspend fun clearHistory() = alertDao.clear()

    /** Deletes one alert; returns it so the UI can offer Undo. */
    suspend fun deleteAlert(id: Long): AlertEntity? = alertDao.get(id)?.also { alertDao.delete(id) }

    suspend fun restoreAlert(alert: AlertEntity) {
        alertDao.insert(alert)   // keeps its id, so it lands back in place
    }

    private fun loadDevice(): SavedDevice? {
        val address = prefs.getString(KEY_ADDRESS, null) ?: return null
        return SavedDevice(address, prefs.getString(KEY_NAME, null) ?: "Touch Sensor")
    }

    private companion object {
        const val TAG = "DeviceRepository"
        const val KEY_ADDRESS = "address"
        const val KEY_NAME = "name"
        const val KEY_PAUSED = "user_disconnected"
    }
}
