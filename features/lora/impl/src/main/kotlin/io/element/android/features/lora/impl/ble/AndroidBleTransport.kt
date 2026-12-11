/*
 * PSST (LORA-CORE): psstCore radios over Bluetooth LE (Android) — MeshCore companion protocol on the Nordic UART
 * service: the app writes one frame per write to RX (6e400002…, write with response), the radio notifies one frame per
 * notification on TX (6e400003…). This class only drives the Android GATT stack; the protocol is PsstCoreClient
 * (libraries/psstcore). All GATT work runs on one handler thread and the stack gets one operation at a time.
 *
 * Connect: connectGatt over LE → request MTU 185 → discover services → bond (the radio requires an authenticated bond
 * with a 6-digit passkey: if the phone is not bonded yet, createBond() makes Android show its pairing dialog, where the
 * user enters the device PIN once) → enable TX notifications → ready. psst never sees, stores or logs the PIN.
 * Reconnecting after a lost link is the manager's job (LoRaManager, backoff 2 s → 30 s).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ble

import android.util.Log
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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import io.element.android.libraries.psstcore.PsstCoreBle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.UUID

/** Why Bluetooth cannot be used right now (the UI explains it). */
enum class BluetoothProblem { Unsupported, Off, PermissionMissing }

/** A psstCore (or MeshCore) radio found by a scan. */
data class DiscoveredRadio(
    val address: String,
    /** Advertised name without the "psstCore-" / "MeshCore-" prefix. */
    val displayName: String,
    val rssi: Int,
    val isPsstCore: Boolean,
)

sealed interface LinkState {
    data class Disconnected(val reason: String?) : LinkState

    data object Connecting : LinkState

    /** Waiting for the user to enter the device PIN in the system pairing dialog. */
    data object Pairing : LinkState

    data object Ready : LinkState
}

@SuppressLint("MissingPermission") // every entry point checks the runtime permissions first
class AndroidBleTransport(private val context: Context) {
    /** Every TX notification = one frame. Called on the BLE handler thread. */
    @Volatile var onFrame: ((ByteArray) -> Unit)? = null

    private val thread = HandlerThread("psst-core-ble").apply { start() }
    private val handler = Handler(thread.looper)
    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _link = MutableStateFlow<LinkState>(LinkState.Disconnected(null))
    val link: StateFlow<LinkState> = _link.asStateFlow()
    private val _radios = MutableStateFlow<List<DiscoveredRadio>>(emptyList())
    val radios: StateFlow<List<DiscoveredRadio>> = _radios.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var bondReceiverRegistered = false
    private var notifyRetries = 0

    // PSST (LORA-CORE): only a connection the user started may open the system pairing dialog; an automatic
    // reconnect to a device that is not bonded (bond removed, pairing cancelled) stops instead of asking again.
    private var allowPairing = false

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
            val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: return
            val address = result.device.address
            val rssi = result.rssi
            handler.post { ingest(address, name, rssi) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed: $errorCode")
            _scanning.value = false
        }
    }

    fun startScan() = handler.post {
        if (_scanning.value || !hasScanPermission() || adapter?.isEnabled != true) return@post
        val scanner = adapter?.bluetoothLeScanner ?: return@post
        _radios.value = emptyList()
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString(PsstCoreBle.SERVICE))).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(listOf(filter), settings, scanCallback)
            _scanning.value = true
        } catch (e: SecurityException) {
            Log.w(TAG, "scan not permitted", e)
        }
    }

    fun stopScan() = handler.post {
        if (!_scanning.value) return@post
        _scanning.value = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan", e)
        }
    }

    private fun ingest(address: String, name: String, rssi: Int) {
        val radio = when {
            name.startsWith(PsstCoreBle.NAME_PREFIX) -> DiscoveredRadio(address, name.removePrefix(PsstCoreBle.NAME_PREFIX), rssi, isPsstCore = true)
            name.startsWith(PsstCoreBle.LEGACY_NAME_PREFIX) -> DiscoveredRadio(address, name.removePrefix(PsstCoreBle.LEGACY_NAME_PREFIX), rssi, isPsstCore = false)
            else -> return
        }
        val list = _radios.value
        val i = list.indexOfFirst { it.address == address }
        // first-seen order inside each group (rows never jump), psstCore radios first, MeshCore ones below
        val next = if (i >= 0) list.toMutableList().also { it[i] = radio } else list + radio
        _radios.value = next.filter { it.isPsstCore } + next.filterNot { it.isPsstCore }
    }

    // MARK: connection

    fun connect(address: String, userInitiated: Boolean = false) = handler.post {
        if (gatt != null) return@post
        allowPairing = userInitiated
        val a = adapter
        when (bluetoothProblem()) {
            BluetoothProblem.Unsupported -> return@post setLink(LinkState.Disconnected("bluetooth unsupported"))
            BluetoothProblem.PermissionMissing -> return@post setLink(LinkState.Disconnected("bluetooth permission missing"))
            BluetoothProblem.Off -> return@post setLink(LinkState.Disconnected("bluetooth off"))
            null -> Unit
        }
        if (a == null || !BluetoothAdapter.checkBluetoothAddress(address)) return@post setLink(LinkState.Disconnected("invalid device address"))
        setLink(LinkState.Connecting)
        notifyRetries = 0
        Log.i(TAG, "connect: gatt to ${address.takeLast(5)}")
        gatt = a.getRemoteDevice(address).connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() = handler.post { closeGatt("disconnected by app") }

    private fun setLink(s: LinkState) {
        _link.value = s
    }

    private fun closeGatt(reason: String?) {
        failPending()
        ops.clear()
        opRunning = false
        current = null
        handler.removeCallbacks(opTimeout)
        unregisterBondReceiver()
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        rx = null
        tx = null
        setLink(LinkState.Disconnected(reason))
    }

    /** Writes one frame (write with response); false when the link is down or the write failed. */
    suspend fun write(frame: ByteArray): Boolean {
        if (_link.value != LinkState.Ready) return false
        val done = CompletableDeferred<Boolean>()
        handler.post {
            val c = rx
            if (c == null || gatt == null) done.complete(false) else enqueue(Op.Write(c, frame, done))
        }
        return withTimeoutOrNull(OP_TIMEOUT_MS + 1_000) { done.await() } ?: false
    }

    // MARK: GATT operation queue (one at a time)

    private sealed interface Op {
        class Write(val c: BluetoothGattCharacteristic, val data: ByteArray, val done: CompletableDeferred<Boolean>) : Op

        data class Notify(val c: BluetoothGattCharacteristic) : Op

        data object Mtu : Op

        data object Discover : Op
    }

    private val ops = ArrayDeque<Op>()
    private var opRunning = false
    private var current: Op? = null
    private val opTimeout = Runnable {
        Log.w(TAG, "GATT operation timed out: ${current?.javaClass?.simpleName}")
        val op = current
        if (op is Op.Write) op.done.complete(false)
        finishOp()
        if (op == Op.Mtu) enqueue(Op.Discover)
    }

    private fun failPending() {
        (current as? Op.Write)?.done?.complete(false)
        ops.forEach { (it as? Op.Write)?.done?.complete(false) }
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
                is Op.Write -> writeCharacteristic(g, op.c, op.data)
                is Op.Notify -> enableNotify(g, op.c)
                Op.Mtu -> g.requestMtu(PsstCoreBle.MTU)
                Op.Discover -> g.discoverServices()
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "GATT op not permitted", e)
            false
        }
        if (!started) {
            finishOp()
            when (op) {
                is Op.Write -> op.done.complete(false)
                Op.Mtu -> enqueue(Op.Discover) // go on with the default MTU
                is Op.Notify -> retryNotify(op.c)
                Op.Discover -> closeGatt("service discovery failed")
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
        val d = c.getDescriptor(UUID.fromString(PsstCoreBle.CCCD)) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
        } else {
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
        }
    }

    private fun retryNotify(c: BluetoothGattCharacteristic) {
        // typically "insufficient authentication / encryption" while the pairing dialog is open
        if (notifyRetries++ < MAX_NOTIFY_RETRIES && gatt != null) {
            handler.postDelayed({ if (gatt != null) enqueue(Op.Notify(c)) }, NOTIFY_RETRY_MS)
        } else {
            closeGatt("notifications could not be enabled")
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
                Log.i(TAG, "connect: mtu=$mtu status=$status")
                enqueue(Op.Discover)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (current == Op.Discover) finishOp()
                servicesDiscovered(g, status)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                val op = current
                if (op is Op.Write) {
                    op.done.complete(status == BluetoothGatt.GATT_SUCCESS)
                    finishOp()
                }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == TX_UUID) {
                val copy = value.copyOf()
                handler.post { onFrame?.invoke(copy) }
            }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return // the variant with the value is called
            if (c.uuid == TX_UUID) {
                val copy = (c.value ?: ByteArray(0)).copyOf()
                handler.post { onFrame?.invoke(copy) }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post {
                val op = current as? Op.Notify ?: return@post
                finishOp()
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    Log.i(TAG, "connect: notifications on, link ready")
                    setLink(LinkState.Ready)
                } else {
                    Log.w(TAG, "connect: enabling notifications failed, status $status")
                    retryNotify(op.c)
                }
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
                Log.i(TAG, "connect: gatt connected")
                enqueue(Op.Mtu)
            }
            BluetoothProfile.STATE_DISCONNECTED -> {
                Log.i(TAG, "link lost: gatt status $status")
                closeGatt(if (status == BluetoothGatt.GATT_SUCCESS) "link closed" else "gatt status $status")
            }
        }
    }

    private fun servicesDiscovered(g: BluetoothGatt, status: Int) {
        val service = g.getService(UUID.fromString(PsstCoreBle.SERVICE))
        rx = service?.getCharacteristic(UUID.fromString(PsstCoreBle.RX))
        tx = service?.getCharacteristic(TX_UUID)
        if (status != BluetoothGatt.GATT_SUCCESS || rx == null || tx == null) {
            Log.w(TAG, "connect: Nordic UART service not found (status $status)")
            closeGatt("not a psstCore device")
            return
        }
        val device = g.device
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            enqueue(Op.Notify(tx!!))
        } else if (_link.value == LinkState.Pairing) {
            // services discovered again (second MTU callback): pairing is already running
            return
        } else if (!allowPairing) {
            Log.i(TAG, "connect: not bonded and not started by the user, no pairing dialog")
            closeGatt(REASON_NOT_PAIRED)
        } else {
            // the radio only talks over an authenticated bond: the system pairing dialog asks for the device PIN
            Log.i(TAG, "connect: not bonded, starting pairing")
            setLink(LinkState.Pairing)
            registerBondReceiver()
            if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) {
                // some stacks start pairing by themselves on the first encrypted access instead
                enqueue(Op.Notify(tx!!))
            }
        }
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
            val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
            @Suppress("DEPRECATION")
            val address = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)?.address
            handler.post { bondChanged(address, state, previous) }
        }
    }

    private fun bondChanged(address: String?, state: Int, previous: Int) {
        val g = gatt ?: return
        if (address != g.device.address) return
        when (state) {
            BluetoothDevice.BOND_BONDED -> {
                Log.i(TAG, "connect: bonded")
                unregisterBondReceiver()
                tx?.let { enqueue(Op.Notify(it)) }
            }
            BluetoothDevice.BOND_NONE -> if (previous == BluetoothDevice.BOND_BONDING) {
                Log.w(TAG, "connect: pairing failed or cancelled")
                closeGatt(REASON_NOT_PAIRED)
            }
        }
    }

    private fun registerBondReceiver() {
        if (bondReceiverRegistered) return
        ContextCompat.registerReceiver(context, bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        bondReceiverRegistered = true
    }

    private fun unregisterBondReceiver() {
        if (!bondReceiverRegistered) return
        runCatching { context.unregisterReceiver(bondReceiver) }
        bondReceiverRegistered = false
    }

    companion object {
        const val TAG = "PsstCore"

        /** Disconnect reason after which psst does not reconnect by itself (the user must choose the device again). */
        const val REASON_NOT_PAIRED = "not paired"
        private val TX_UUID: UUID = UUID.fromString(PsstCoreBle.TX)
        private const val OP_TIMEOUT_MS = 10_000L
        private const val NOTIFY_RETRY_MS = 1_500L
        private const val MAX_NOTIFY_RETRIES = 40
    }
}
