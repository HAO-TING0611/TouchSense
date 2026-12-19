package edu.saihs.touchsense.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** A TouchSense device seen while scanning. */
data class ScannedDevice(val address: String, val name: String, val rssi: Int)

/**
 * Thin coroutine wrapper over [BluetoothGatt] for one TouchSense device.
 *
 * GATT allows a single outstanding operation, so every read/write/MTU/descriptor
 * call goes through [opMutex] and waits for its callback. Notifications arrive on
 * [events]. Callers must hold BLUETOOTH_SCAN / BLUETOOTH_CONNECT (checked in the UI).
 */
@SuppressLint("MissingPermission")
class BleClient(private val context: Context) {

    sealed interface Event {
        data object Ready : Event
        data class Disconnected(val status: Int) : Event
        data class Notification(val uuid: UUID, val value: ByteArray) : Event
    }

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager.adapter

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 64)
    val events: SharedFlow<Event> = _events

    private var gatt: BluetoothGatt? = null
    private val opMutex = Mutex()
    @Volatile private var pending: CompletableDeferred<Any?>? = null
    @Volatile private var connectResult: CompletableDeferred<Boolean>? = null

    val isBluetoothOn: Boolean get() = adapter?.isEnabled == true

    /** Scans for devices advertising the TouchSense service until the flow is cancelled. */
    fun scan(): Flow<ScannedDevice> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: "Touch Sensor"
                trySend(ScannedDevice(result.device.address, name, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("Scan failed: $errorCode"))
            }
        }
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(BleProtocol.SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(filters, settings, callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    /**
     * Connects, raises the MTU, discovers services and subscribes to status + alert.
     * Returns false on failure (and leaves the client disconnected).
     */
    suspend fun connect(address: String): Boolean {
        disconnect()
        val device: BluetoothDevice = adapter?.getRemoteDevice(address) ?: return false
        val result = CompletableDeferred<Boolean>()
        connectResult = result
        // The BluetoothGattConnectionSettings overload is API 37+; minSdk is 36.
        @Suppress("DEPRECATION")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        val connected = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { result.await() } ?: false
        if (!connected) {
            disconnect()
            return false
        }
        val g = gatt ?: return false
        val ok = runOp { g.requestMtu(BleProtocol.MTU) } != null &&
            runOp { g.discoverServices() } != null &&
            g.getService(BleProtocol.SERVICE) != null &&
            enableNotifications(BleProtocol.STATUS) &&
            enableNotifications(BleProtocol.ALERT)
        if (!ok) {
            Log.w(TAG, "GATT setup failed")
            disconnect()
            return false
        }
        _events.tryEmit(Event.Ready)
        return true
    }

    fun disconnect() {
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        pending?.complete(null)
        pending = null
        connectResult?.complete(false)
        connectResult = null
    }

    suspend fun read(uuid: UUID): ByteArray? {
        val g = gatt ?: return null
        val c = characteristic(uuid) ?: return null
        return runOp { g.readCharacteristic(c) } as? ByteArray
    }

    suspend fun write(uuid: UUID, value: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = characteristic(uuid) ?: return false
        return runOp {
            g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } != null
    }

    private suspend fun enableNotifications(uuid: UUID): Boolean {
        val g = gatt ?: return false
        val c = characteristic(uuid) ?: return false
        if (!g.setCharacteristicNotification(c, true)) return false
        val cccd = c.getDescriptor(BleProtocol.CCCD) ?: return false
        return runOp {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } != null
    }

    private fun characteristic(uuid: UUID) = gatt?.getService(BleProtocol.SERVICE)?.getCharacteristic(uuid)

    /**
     * Starts one GATT operation and waits for its callback.
     * Returns the callback's result (Unit or a ByteArray), or null on failure/timeout.
     */
    private suspend fun runOp(start: () -> Boolean): Any? = opMutex.withLock {
        val d = CompletableDeferred<Any?>()
        pending = d
        if (!start()) {
            pending = null
            return@withLock null
        }
        val r = withTimeoutOrNull(OP_TIMEOUT_MS) { d.await() }
        pending = null
        r
    }

    private fun finishOp(ok: Boolean, value: Any? = Unit) {
        pending?.complete(if (ok) value else null)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g != gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connectResult?.complete(true)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "Disconnected, status=$status")
                val wasConnecting = connectResult?.isActive == true
                connectResult?.complete(false)
                pending?.complete(null)
                g.close()
                gatt = null
                if (!wasConnecting) _events.tryEmit(Event.Disconnected(status))
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "MTU $mtu")
            finishOp(true)   // a smaller MTU still works; only SET_WIFI needs more than 23
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) =
            finishOp(status == BluetoothGatt.GATT_SUCCESS)

        override fun onCharacteristicRead(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) = finishOp(status == BluetoothGatt.GATT_SUCCESS, value)

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finishOp(status == BluetoothGatt.GATT_SUCCESS)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            finishOp(status == BluetoothGatt.GATT_SUCCESS)

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            _events.tryEmit(Event.Notification(c.uuid, value))
        }
    }

    private companion object {
        const val TAG = "BleClient"
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val OP_TIMEOUT_MS = 5_000L
    }
}
