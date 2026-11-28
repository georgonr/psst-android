/*
 * PSST (D99): the psst LoRa section of this phone — one Meshtastic radio over Bluetooth, the Meshtastic client
 * (libraries/psstmesh), linked psst contacts. App-wide (one radio per phone, whichever psst account is open); the
 * radio stays connected while the app runs, like on iOS. Created lazily: nothing (no Bluetooth, no key) is touched
 * before the user opens LoRa, opens the details of a 1:1 chat, or a LoRa card shows up in a chat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.lora.impl.ble.AndroidBleTransport
import io.element.android.features.lora.impl.ble.BluetoothProblem
import io.element.android.libraries.cryptography.api.EncryptionDecryptionService
import io.element.android.libraries.cryptography.api.SecretKeyRepository
import io.element.android.libraries.di.annotations.AppCoroutineScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.psstmesh.ClientState
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.DiscoveredRadio
import io.element.android.libraries.psstmesh.JsonFileLabStateStore
import io.element.android.libraries.psstmesh.LabIdentity
import io.element.android.libraries.psstmesh.LabPeer
import io.element.android.libraries.psstmesh.LoRaMessage
import io.element.android.libraries.psstmesh.MeshClient
import io.element.android.libraries.psstmesh.PeerCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import java.io.File

@SingleIn(AppScope::class)
@Inject
class LoRaManager(
    @ApplicationContext private val context: Context,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val secretKeyRepository: SecretKeyRepository,
    private val encryptionDecryptionService: EncryptionDecryptionService,
) {
    private val dir: File get() = File(context.noBackupFilesDir, "psst-lora")

    private val _revision = MutableStateFlow(0L)

    /** Bumps on every change (client state, nodes, messages, peers, scan results, battery). */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** The psst account this phone uses in its card (set when LoRa or a chat opens). */
    @Volatile var matrixUserId: String? = null

    @Volatile var displayName: String? = null

    private val core: Core by lazy { Core() }

    private inner class Core {
        val transport = AndroidBleTransport(context)
        val identity: Deferred<LabIdentity> = appScope.async(Dispatchers.IO) {
            KeystoreLabKeyStore(File(dir, "x25519.key.enc"), secretKeyRepository, encryptionDecryptionService).loadOrCreateIdentity()
        }
        val client = MeshClient(
            transport = transport,
            store = JsonFileLabStateStore(File(dir, "lora-state.json")),
            identityProvider = { runBlocking { identity.await() } },
            scope = appScope,
        )

        init {
            client.labState.lastDeviceId?.let { transport.targetAddress = it }
            merge(client.revision, transport.radios, transport.scanning, transport.battery, transport.rssi)
                .onEach { _revision.value = _revision.value + 1 }
                .launchIn(appScope)
        }
    }

    val client: MeshClient get() = core.client
    val transport: AndroidBleTransport get() = core.transport

    // MARK: device

    val clientState: ClientState get() = client.state
    val hasRememberedDevice: Boolean get() = transport.targetAddress != null
    val rememberedDeviceName: String? get() = client.labState.lastDeviceName
    val radios: List<DiscoveredRadio> get() = transport.radios.value
    val scanning: Boolean get() = transport.scanning.value
    val battery: Int? get() = transport.battery.value ?: client.myNode?.batteryLevel
    val bleRssi: Int? get() = transport.rssi.value
    fun bluetoothProblem(): BluetoothProblem? = transport.bluetoothProblem()

    fun startScan() {
        transport.clearScanResults()
        transport.startScan()
        bump()
    }

    fun stopScan() {
        transport.stopScan()
        bump()
    }

    fun connect(radio: DiscoveredRadio) {
        transport.stopScan()
        client.disconnect()
        transport.targetAddress = radio.id
        client.rememberDevice(radio.id, radio.name)
        client.connect()
    }

    /** Reconnects to the remembered radio (when the LoRa screen opens) — only with the permission already granted. */
    fun reconnectIfNeeded() {
        if (!hasRememberedDevice || !transport.hasConnectPermission()) return
        if (client.state is ClientState.Disconnected) client.connect()
    }

    fun disconnect() = client.disconnect()

    fun forgetDevice() {
        client.disconnect()
        transport.targetAddress = null
        client.rememberDevice(null, null)
    }

    // MARK: messages

    fun send(text: String, conversation: Conversation, encrypted: Boolean): LoRaMessage =
        if (encrypted && conversation is Conversation.Direct) client.sendEncrypted(text, conversation.node) else client.sendText(text, conversation)

    fun isLinked(node: Long) = client.peer(node) != null

    /** Conversations that have messages, newest first. */
    fun conversations(): List<Conversation> =
        client.labState.messages.groupBy { it.conversation }.mapValues { (_, v) -> v.maxOf { it.date } }.entries
            .sortedByDescending { it.value }.map { it.key }

    // MARK: cards

    fun myCard(): PeerCard? = client.myCard(matrixUserId, displayName ?: matrixUserId?.drop(1)?.substringBefore(':') ?: "psst")

    fun linkScanned(text: String): PeerCard? = client.linkScanned(text)

    fun unlink(node: Long) = client.unlink(node)

    fun peers(): List<LabPeer> = client.labState.peers.values.sortedByDescending { it.linkedAt }

    private fun bump() {
        _revision.value = _revision.value + 1
    }
}
