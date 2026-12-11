/*
 * PSST (LORA-CORE): the psstCore radio of this phone — one radio per phone (app scope), whichever psst account is
 * open. Remembers the radio (address + name in app-private SharedPreferences, no secrets) and reconnects by itself: on
 * app start (session start), when Bluetooth turns on and after a lost link (backoff 2 s → 30 s) — only with the
 * Bluetooth permission already granted (it is asked only when the user searches for a device).
 *
 * After the link is ready: the client's connect sequence (APP_START …), then the Slovak preset (§2) if the radio
 * differs, nothing else is changed on the radio. Also: the one-time Meshtastic migration (§9) and deleting the LoRa
 * data of an account when it logs out.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import android.util.Log
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.lora.impl.ble.AndroidBleTransport
import io.element.android.features.lora.impl.ble.BluetoothProblem
import io.element.android.features.lora.impl.ble.DiscoveredRadio
import io.element.android.features.lora.impl.ble.LinkState
import io.element.android.libraries.cryptography.api.SecretKeyRepository
import io.element.android.libraries.di.annotations.AppCoroutineScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.psstcore.CoreSnapshot
import io.element.android.libraries.psstcore.LoRaAccountStore
import io.element.android.libraries.psstcore.PsstCoreClient
import io.element.android.libraries.psstcore.SlovakPreset
import io.element.android.libraries.sessionstorage.api.observer.SessionListener
import io.element.android.libraries.sessionstorage.api.observer.SessionObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

enum class RadioPhase { NoDevice, Unsupported, PermissionMissing, BluetoothOff, Disconnected, Connecting, Ready }

data class RadioState(
    val phase: RadioPhase = RadioPhase.NoDevice,
    val deviceName: String? = null,
    val snapshot: CoreSnapshot = CoreSnapshot(),
    /** The Slovak preset was set during this connection (one-line info). */
    val presetJustSet: Boolean = false,
) {
    val isReady: Boolean get() = phase == RadioPhase.Ready && snapshot.selfInfo != null
}

@SingleIn(AppScope::class)
@Inject
class LoRaManager(
    @ApplicationContext private val context: Context,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val secretKeyRepository: SecretKeyRepository,
    sessionObserver: SessionObserver,
) {
    private val prefs = context.getSharedPreferences("psst_core_radio", Context.MODE_PRIVATE)
    val transport = AndroidBleTransport(context)
    val client = PsstCoreClient(
        scope = appScope,
        write = transport::write,
        log = { Log.i(TAG, it) },
    )

    private val wantConnect = MutableStateFlow(false)
    private val handshakeDone = MutableStateFlow(false)
    private val presetJustSet = MutableStateFlow(false)
    private val _address = MutableStateFlow(prefs.getString(KEY_ADDRESS, null))
    private val _name = MutableStateFlow(prefs.getString(KEY_NAME, null))
    /** Bumped when Bluetooth is turned on / off, so the phase is recomputed. */
    private val bluetoothTick = MutableStateFlow(0)
    private var started = false
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0

    val state: StateFlow<RadioState> = combine(
        transport.link,
        client.snapshot,
        handshakeDone,
        presetJustSet,
        combine(_address, _name, bluetoothTick) { a, n, _ -> a to n },
    ) { link, snapshot, done, preset, (address, name) ->
        val problem = transport.bluetoothProblem()
        val phase = when {
            address == null -> RadioPhase.NoDevice
            problem == BluetoothProblem.Unsupported -> RadioPhase.Unsupported
            problem == BluetoothProblem.PermissionMissing -> RadioPhase.PermissionMissing
            problem == BluetoothProblem.Off -> RadioPhase.BluetoothOff
            link == LinkState.Ready && done -> RadioPhase.Ready
            link == LinkState.Connecting || link == LinkState.Pairing || link == LinkState.Ready -> RadioPhase.Connecting
            else -> RadioPhase.Disconnected
        }
        RadioState(phase = phase, deviceName = name, snapshot = snapshot, presetJustSet = preset)
    }.stateIn(appScope, SharingStarted.Eagerly, RadioState())

    val radios: StateFlow<List<DiscoveredRadio>> get() = transport.radios
    val scanning: StateFlow<Boolean> get() = transport.scanning

    /** The session that receives incoming LoRa messages (the account in use). */
    @Volatile var activeSessionId: String? = null

    // MARK: migration (§9)

    private val oldDir get() = File(context.noBackupFilesDir, "psst-lora")
    private val _migrationPending = MutableStateFlow(false)
    val migrationPending: StateFlow<Boolean> = _migrationPending.asStateFlow()

    init {
        transport.onFrame = client::onFrame
        transport.link.onEach(::onLinkChanged).launchIn(appScope)
        sessionObserver.addListener(object : SessionListener {
            override suspend fun onSessionDeleted(userId: String, wasLastSession: Boolean) {
                // LoRa messages, cards and channel secrets of an account go with the account (logout)
                LoRaAccountStore(accountFile(context, userId)).delete()
                Log.i(TAG, "account data deleted (logout)")
            }
        })
        appScope.launch(Dispatchers.IO) { checkMigration() }
    }

    private suspend fun checkMigration() {
        val stateFile = File(oldDir, "lora-state.json")
        if (!oldDir.exists()) return
        val hadRadio = runCatching { stateFile.exists() && stateFile.readText().contains("\"lastDeviceId\"") }.getOrDefault(false)
        if (hadRadio) {
            _migrationPending.value = true
        } else {
            deleteOldData()
        }
    }

    fun acknowledgeMigration() {
        _migrationPending.value = false
        appScope.launch(Dispatchers.IO) { deleteOldData() }
    }

    private suspend fun deleteOldData() {
        // Meshtastic-era data: X25519 key (wrapped by a Keystore key), cards, radio id, conversations
        oldDir.deleteRecursively()
        runCatching { secretKeyRepository.deleteKey(OLD_KEY_ALIAS) }
        Log.i(TAG, "old Meshtastic LoRa data deleted")
    }

    // MARK: lifecycle

    /** Session start: watch Bluetooth and reconnect to the remembered radio. */
    @Synchronized
    fun ensureStarted() {
        if (started) return
        started = true
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    val s = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (s == BluetoothAdapter.STATE_ON) {
                        Log.i(TAG, "bluetooth on: reconnecting")
                        reconnectAttempts = 0
                        reconnectIfRemembered()
                    }
                    bluetoothTick.update { it + 1 }
                }
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        reconnectIfRemembered()
        // battery every 5 min while connected
        appScope.launch {
            while (true) {
                delay(BATTERY_INTERVAL_MS)
                if (state.value.isReady) client.refreshBattery()
            }
        }
    }

    /** Only with the permission already granted: never asks for anything by itself. */
    fun reconnectIfRemembered() {
        val address = _address.value ?: return
        if (!transport.hasConnectPermission()) return
        wantConnect.value = true
        transport.connect(address)
    }

    fun connect(radio: DiscoveredRadio) {
        transport.stopScan()
        if (_address.value != radio.address) {
            transport.disconnect()
        }
        prefs.edit {
            putString(KEY_ADDRESS, radio.address)
            putString(KEY_NAME, radio.displayName)
        }
        _address.value = radio.address
        _name.value = radio.displayName
        reconnectAttempts = 0
        wantConnect.value = true
        Log.i(TAG, "connect: user chose a device")
        transport.connect(radio.address, userInitiated = true)
    }

    /** "Odpojiť": stays disconnected until the next app start / Bluetooth on / user action. */
    fun disconnect() {
        wantConnect.value = false
        reconnectJob?.cancel()
        transport.disconnect()
    }

    /** "Zabudnúť zariadenie". The system bond stays (Android settings) — psst just stops using the radio. */
    fun forget() {
        disconnect()
        prefs.edit { clear() }
        _address.value = null
        _name.value = null
    }

    fun startScan() = transport.startScan()

    fun stopScan() = transport.stopScan()

    fun bluetoothProblem(): BluetoothProblem? = transport.bluetoothProblem()

    private fun onLinkChanged(link: LinkState) {
        when (link) {
            LinkState.Ready -> {
                reconnectAttempts = 0
                appScope.launch { handshake() }
            }
            is LinkState.Disconnected -> {
                handshakeDone.value = false
                presetJustSet.value = false
                client.reset()
                if (link.reason == AndroidBleTransport.REASON_NOT_PAIRED) {
                    // PSST (LORA-CORE): no reconnect loop with pairing dialogs — the user chooses the device again
                    wantConnect.value = false
                    reconnectJob?.cancel()
                    Log.i(TAG, "not paired: automatic reconnect stopped")
                } else if (wantConnect.value && link.reason != "disconnected by app") {
                    scheduleReconnect()
                }
            }
            LinkState.Connecting, LinkState.Pairing -> Unit
        }
    }

    private suspend fun handshake() {
        val self = client.start()
        if (self == null) {
            Log.w(TAG, "connect: no SELF_INFO, dropping the link")
            transport.disconnect()
            if (wantConnect.value) scheduleReconnect()
            return
        }
        if (!SlovakPreset.matches(self.radio)) {
            val ok = client.setRadioParams(SlovakPreset.params)
            Log.i(TAG, "preset set: ok=$ok (was ${self.radio.freqKhz} kHz / ${self.radio.bwHz} Hz / SF ${self.radio.sf} / CR ${self.radio.cr})")
            presetJustSet.value = ok
        } else {
            Log.i(TAG, "preset ok")
        }
        handshakeDone.value = true
        Log.i(TAG, "connected: ready")
    }

    private fun scheduleReconnect() {
        if (_address.value == null) return
        reconnectJob?.cancel()
        val delayMs = minOf(MAX_BACKOFF_MS, MIN_BACKOFF_MS * (1L shl minOf(reconnectAttempts, 4)))
        reconnectAttempts++
        Log.i(TAG, "reconnect in ${delayMs / 1000} s")
        reconnectJob = appScope.launch {
            delay(delayMs)
            if (wantConnect.value && transport.link.value is LinkState.Disconnected && transport.bluetoothProblem() == null) {
                _address.value?.let { transport.connect(it) }
            }
        }
    }

    companion object {
        const val TAG = AndroidBleTransport.TAG
        private const val KEY_ADDRESS = "address"
        private const val KEY_NAME = "name"
        private const val OLD_KEY_ALIAS = "psst_lora_x25519_wrap"
        private const val MIN_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val BATTERY_INTERVAL_MS = 5 * 60_000L

        /** One JSON file per account in the no-backup dir (app-private, never in backups). */
        fun accountFile(context: Context, userId: String): File {
            val hash = MessageDigest.getInstance("SHA-256").digest(userId.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
            return File(File(context.noBackupFilesDir, "psst-core"), "$hash.json")
        }
    }
}
