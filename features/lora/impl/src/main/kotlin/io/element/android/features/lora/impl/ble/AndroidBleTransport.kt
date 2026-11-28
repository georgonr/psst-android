/*
 * PSST (D99): Meshtastic Client API over Bluetooth LE (Android). The protocol logic (read FromRadio until empty after
 * every write and FromNum notification, serialized writes) is BleSession in libraries/psstmesh; this class only drives
 * the Android GATT stack, following the approach of the official Meshtastic Android app (connectGatt over LE,
 * request MTU 512, discover the 6ba1b218… service, enable FromNum notifications, write ToRadio with response).
 * All GATT work runs on one handler thread and the stack gets one operation at a time (Android drops parallel ones).
 *
 * Pairing: Meshtastic radios require an encrypted (bonded) link. Android starts pairing by itself when the first
 * FromRadio read fails with "insufficient authentication/encryption" and shows the PIN dialog (PIN on the radio's
 * screen, or the fixed PIN configured on the radio — often 123456); the read is retried meanwhile.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.os.HandlerCompat
import io.element.android.libraries.psstmesh.BleLink
import io.element.android.libraries.psstmesh.BleSession
import io.element.android.libraries.psstmesh.DiscoveredRadio
import io.element.android.libraries.psstmesh.MeshTransport
import io.element.android.libraries.psstmesh.MeshtasticBle
import io.element.android.libraries.psstmesh.ScanList
import io.element.android.libraries.psstmesh.TransportState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.ArrayDeque
import java.util.UUID

/** Why Bluetooth cannot be used right now (the UI explains it). */
enum class BluetoothProblem { Unsupported, Off, PermissionMissing }

@SuppressLint("MissingPermission") // every entry point checks the runtime permissions first (hasConnectPermission / hasScanPermission)
class AndroidBleTransport(private val context: Context) : MeshTransport, BleLink {
    override var onFromRadio: ((ByteArray) -> Unit)?
        get() = session.onFromRadio
        set(value) {
            session.onFromRadio = value
        }
    override var onStateChange: ((TransportState) -> Unit)? = null

    private val thread = HandlerThread("psst-lora-ble").apply { start() }
    private val handler = Handler(thread.looper)
    private val session = BleSession().also { it.link = this }
    private val manager get() = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter

    /** Address of the radio to connect to. */
    @Volatile var targetAddress: String? = null

    private val _radios = MutableStateFlow<List<DiscoveredRadio>>(emptyList())
    val radios: StateFlow<List<DiscoveredRadio>> = _radios.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> = _battery.asStateFlow()
    private val _rssi = MutableStateFlow<Int?>(null)
    val rssi: StateFlow<Int?> = _rssi.asStateFlow()

    private val scanList = ScanList(RADIOS_INTERVAL_MS)
    private var flushScheduled = false
    private var gatt: BluetoothGatt? = null
    private var toRadio: BluetoothGattCharacteristic? = null
    private var fromRadio: BluetoothGattCharacteristic? = null
    private var fromNum: BluetoothGattCharacteristic? = null
    private var batteryLevel: BluetoothGattCharacteristic? = null
    private var wantConnect = false
    private var readErrors = 0
    private var reconnectAttempts = 0

    // MARK: permissions / adapter

    fun bluetoothProblem(): BluetoothProblem? {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) || adapter == null) return BluetoothProblem.Unsupported
        if (!hasConnectPermission()) return BluetoothProblem.PermissionMissing
        if (adapter?.isEnabled != true) return BluetoothProblem.Off
        return null
    }

    fun hasConnectPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT)

    fun hasScanPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        // API ≤ 30: BLE scan results need a location permission (FINE on 29–30)
        granted(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    // MARK: scanning

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val address = result.device.address
            val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: "Meshtastic"
            val rssi = result.rssi
            handler.post { ingest(address, name, rssi) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
        }

        override fun onScanFailed(errorCode: Int) {
            Timber.w("PSST LoRa: BLE scan failed: $errorCode")
            _scanning.value = false
        }
    }

    fun startScan() = handler.post {
        if (_scanning.value || !hasScanPermission() || adapter?.isEnabled != true) return@post
        val scanner = adapter?.bluetoothLeScanner ?: return@post
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString(MeshtasticBle.SERVICE))).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(listOf(filter), settings, scanCallback)
            _scanning.value = true
        } catch (e: SecurityException) {
            Timber.w(e, "PSST LoRa: scan not permitted")
        }
    }

    fun stopScan() = handler.post {
        if (!_scanning.value) return@post
        _scanning.value = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Timber.w(e, "PSST LoRa: stopScan")
        }
    }

    fun clearScanResults() = handler.post {
        scanList.clear()
        _radios.value = emptyList()
    }

    private fun ingest(address: String, name: String, rssi: Int) {
        val now = System.currentTimeMillis()
        if (scanList.ingest(address, name, rssi, now)) _radios.value = scanList.published
        scheduleFlush(now)
        if (wantConnect && gatt == null && address == targetAddress) connectTarget()
    }

    private fun scheduleFlush(now: Long) {
        val delay = scanList.nextFlushDelay(now) ?: return
        if (flushScheduled) return
        flushScheduled = true
        handler.postDelayed({
            flushScheduled = false
            val t = System.currentTimeMillis()
            if (scanList.flush(t)) _radios.value = scanList.published
            scheduleFlush(t)
        }, delay)
    }

    // MARK: MeshTransport

    override fun start() {
        handler.post {
            wantConnect = true
            reconnectAttempts = 0
            onStateChange?.invoke(TransportState.Connecting)
            when (bluetoothProblem()) {
                BluetoothProblem.Unsupported -> onStateChange?.invoke(TransportState.Disconnected("bluetooth unsupported"))
                BluetoothProblem.PermissionMissing -> onStateChange?.invoke(TransportState.Disconnected("bluetooth permission missing"))
                BluetoothProblem.Off -> onStateChange?.invoke(TransportState.Disconnected("bluetooth off"))
                null -> connectTarget()
            }
        }
    }

    private fun connectTarget() {
        val address = targetAddress
        val a = adapter
        if (address == null || a == null) {
            onStateChange?.invoke(TransportState.Disconnected("no device selected"))
            return
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            onStateChange?.invoke(TransportState.Disconnected("invalid device address"))
            return
        }
        gatt?.close()
        val device: BluetoothDevice = a.getRemoteDevice(address)
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    override fun send(toRadio: ByteArray) {
        handler.post { session.send(toRadio) }
    }

    override fun stop() {
        handler.post {
            wantConnect = false
            handler.removeCallbacksAndMessages(RECONNECT_TOKEN)
            handler.removeCallbacksAndMessages(RSSI_TOKEN)
            disconnectGatt()
            onStateChange?.invoke(TransportState.Disconnected(null))
        }
    }

    private fun disconnectGatt() {
        session.reset()
        ops.clear()
        opRunning = false
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        toRadio = null
        fromRadio = null
        fromNum = null
        batteryLevel = null
        _rssi.value = null
    }

    // MARK: BleLink (called by BleSession on the handler thread)

    override fun readFromRadio() {
        val c = fromRadio ?: return
        enqueue(Op.Read(c))
    }

    override fun writeToRadio(data: ByteArray) {
        val c = toRadio ?: return
        enqueue(Op.Write(c, data))
    }

    override fun subscribeFromNum() {
        val c = fromNum ?: return
        enqueue(Op.Notify(c))
    }

    // MARK: GATT operation queue (one at a time)

    private sealed interface Op {
        data class Read(val c: BluetoothGattCharacteristic) : Op
        class Write(val c: BluetoothGattCharacteristic, val data: ByteArray) : Op
        data class Notify(val c: BluetoothGattCharacteristic) : Op
        data object Mtu : Op
        data object Discover : Op
        data object Rssi : Op
    }

    private val ops = ArrayDeque<Op>()
    private var opRunning = false
    private var current: Op? = null
    private val opTimeout = Runnable {
        Timber.w("PSST LoRa: GATT operation timed out: $current")
        val op = current
        finishOp()
        if (op is Op.Read && op.c.uuid == UUID.fromString(MeshtasticBle.FROM_RADIO)) session.didRead(null, IllegalStateException("timeout"))
        if (op is Op.Write) session.didWrite(IllegalStateException("timeout"))
    }

    private fun enqueue(op: Op) {
        ops.addLast(op)
        runNext()
    }

    private fun runNext() {
        if (opRunning) return
        val g = gatt ?: return
        val op = ops.pollFirst() ?: return
        opRunning = true
        current = op
        handler.postDelayed(opTimeout, OP_TIMEOUT_MS)
        val started = try {
            when (op) {
                is Op.Read -> g.readCharacteristic(op.c)
                is Op.Write -> writeCharacteristic(g, op.c, op.data)
                is Op.Notify -> enableNotify(g, op.c)
                Op.Mtu -> g.requestMtu(MeshtasticBle.MTU)
                Op.Discover -> g.discoverServices()
                Op.Rssi -> g.readRemoteRssi()
            }
        } catch (e: SecurityException) {
            Timber.w(e, "PSST LoRa: GATT op not permitted")
            false
        }
        if (!started) {
            finishOp()
            when (op) {
                is Op.Read -> if (op.c.uuid == UUID.fromString(MeshtasticBle.FROM_RADIO)) session.didRead(null, IllegalStateException("read not started"))
                is Op.Write -> session.didWrite(IllegalStateException("write not started"))
                Op.Mtu -> enqueue(Op.Discover) // continue with the default MTU
                else -> Unit
            }
        }
    }

    private fun finishOp() {
        handler.removeCallbacks(opTimeout)
        opRunning = false
        current = null
        runNext()
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristic(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = data
            g.writeCharacteristic(c)
        }

    @Suppress("DEPRECATION")
    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val d = c.getDescriptor(UUID.fromString(MeshtasticBle.CCCD)) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
        } else {
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
        }
    }

    // MARK: GATT callbacks (binder threads → handler thread)

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post { connectionChanged(g, status, newState) }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (current == Op.Mtu) finishOp()
                enqueue(Op.Discover)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (current == Op.Discover) finishOp()
                servicesDiscovered(g, status)
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handler.post { characteristicRead(g, c.uuid, value, status) }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return // the variant with the value is called
            val value = c.value ?: ByteArray(0)
            handler.post { characteristicRead(g, c.uuid, value, status) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (current is Op.Write) finishOp()
                session.didWrite(if (status == BluetoothGatt.GATT_SUCCESS) null else IllegalStateException("write status $status"))
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handler.post { characteristicChanged(c.uuid, value) }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            val value = c.value ?: ByteArray(0)
            handler.post { characteristicChanged(c.uuid, value) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { if (current is Op.Notify) finishOp() }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            handler.post {
                if (current == Op.Rssi) finishOp()
                if (status == BluetoothGatt.GATT_SUCCESS) _rssi.value = rssi
            }
        }
    }

    private fun connectionChanged(g: BluetoothGatt, status: Int, newState: Int) {
        if (g != gatt) {
            runCatching { g.close() }
            return
        }
        when (newState) {
            BluetoothProfile.STATE_CONNECTED -> {
                reconnectAttempts = 0
                readErrors = 0
                enqueue(Op.Mtu)
            }
            BluetoothProfile.STATE_DISCONNECTED -> {
                disconnectGatt()
                onStateChange?.invoke(TransportState.Disconnected(if (status == BluetoothGatt.GATT_SUCCESS) null else "GATT status $status"))
                if (wantConnect) scheduleReconnect()
            }
        }
    }

    private fun scheduleReconnect() {
        // radio out of range / rebooted: try again with a growing delay (Android keeps no pending connect for us)
        val delay = minOf(30_000L, 2_000L * (1L shl minOf(reconnectAttempts, 4)))
        reconnectAttempts++
        HandlerCompat.postDelayed(handler, {
            if (wantConnect && gatt == null && bluetoothProblem() == null) {
                onStateChange?.invoke(TransportState.Connecting)
                connectTarget()
            }
        }, RECONNECT_TOKEN, delay)
    }

    private fun servicesDiscovered(g: BluetoothGatt, status: Int) {
        val service = g.getService(UUID.fromString(MeshtasticBle.SERVICE))
        toRadio = service?.getCharacteristic(UUID.fromString(MeshtasticBle.TO_RADIO))
        fromRadio = service?.getCharacteristic(UUID.fromString(MeshtasticBle.FROM_RADIO))
        fromNum = service?.getCharacteristic(UUID.fromString(MeshtasticBle.FROM_NUM))
        batteryLevel = g.getService(UUID.fromString(MeshtasticBle.BATTERY_SERVICE))?.getCharacteristic(UUID.fromString(MeshtasticBle.BATTERY_LEVEL))
        if (status != BluetoothGatt.GATT_SUCCESS || toRadio == null || fromRadio == null || fromNum == null) {
            Timber.w("PSST LoRa: Meshtastic service not found (status $status)")
            wantConnect = false
            disconnectGatt()
            onStateChange?.invoke(TransportState.Disconnected("not a Meshtastic radio"))
            return
        }
        batteryLevel?.let {
            enqueue(Op.Read(it))
            enqueue(Op.Notify(it))
        }
        session.linkReady()
        onStateChange?.invoke(TransportState.Connected)
        scheduleRssi()
    }

    private fun scheduleRssi() {
        HandlerCompat.postDelayed(handler, {
            if (gatt != null && session.ready) {
                enqueue(Op.Rssi)
                scheduleRssi()
            }
        }, RSSI_TOKEN, RSSI_INTERVAL_MS)
    }

    private fun characteristicRead(g: BluetoothGatt, uuid: UUID, value: ByteArray, status: Int) {
        if (g != gatt) return
        if (current is Op.Read) finishOp()
        when (uuid) {
            UUID.fromString(MeshtasticBle.FROM_RADIO) -> {
                val error = if (status == BluetoothGatt.GATT_SUCCESS) null else IllegalStateException("read status $status")
                session.didRead(value, error)
                if (error != null && readErrors < MAX_READ_RETRIES) {
                    // typically "insufficient authentication / encryption" while pairing runs — try again shortly
                    readErrors++
                    handler.postDelayed({ session.drain() }, READ_RETRY_MS)
                } else if (error == null) {
                    readErrors = 0
                }
            }
            UUID.fromString(MeshtasticBle.BATTERY_LEVEL) -> value.firstOrNull()?.let { _battery.value = it.toInt() and 0xFF }
        }
    }

    private fun characteristicChanged(uuid: UUID, value: ByteArray) {
        when (uuid) {
            UUID.fromString(MeshtasticBle.FROM_NUM) -> session.didNotifyFromNum()
            UUID.fromString(MeshtasticBle.BATTERY_LEVEL) -> value.firstOrNull()?.let { _battery.value = it.toInt() and 0xFF }
        }
    }

    companion object {
        private const val RADIOS_INTERVAL_MS = 500L
        private const val OP_TIMEOUT_MS = 10_000L
        private const val READ_RETRY_MS = 1_500L
        private const val MAX_READ_RETRIES = 20
        private const val RSSI_INTERVAL_MS = 10_000L
        private val RECONNECT_TOKEN = Any()
        private val RSSI_TOKEN = Any()
    }
}
