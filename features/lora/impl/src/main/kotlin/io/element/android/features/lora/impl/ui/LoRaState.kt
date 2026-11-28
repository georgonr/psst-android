/*
 * PSST (D99): UI state of the psst LoRa screens (one snapshot of the LoRa manager, shared by all LoRa screens).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import androidx.compose.runtime.Immutable
import io.element.android.features.lora.impl.ble.BluetoothProblem
import io.element.android.libraries.psstmesh.ChannelInfo
import io.element.android.libraries.psstmesh.ClientState
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.DiscoveredRadio
import io.element.android.libraries.psstmesh.LabPeer
import io.element.android.libraries.psstmesh.LoRaMessage
import io.element.android.libraries.psstmesh.MeshEvent
import io.element.android.libraries.psstmesh.MeshNode
import io.element.android.libraries.psstmesh.PeerCard

@Immutable
data class ConversationSummary(
    val conversation: Conversation,
    val title: String?,
    val lastText: String?,
    val linked: Boolean,
)

@Immutable
data class LoRaState(
    val clientState: ClientState,
    val bluetoothProblem: BluetoothProblem?,
    val hasRememberedDevice: Boolean,
    val rememberedDeviceName: String?,
    val myNode: MeshNode?,
    val region: String?,
    val modemPreset: String?,
    val firmware: String?,
    val battery: Int?,
    val bleRssi: Int?,
    val lastEvent: MeshEvent?,
    val channels: List<ChannelInfo>,
    val conversations: List<ConversationSummary>,
    val nodes: List<MeshNode>,
    val peers: List<LabPeer>,
    val radios: List<DiscoveredRadio>,
    val scanning: Boolean,
    val myCard: PeerCard?,
    val eventSink: (LoRaEvent) -> Unit,
    /** Messages of a conversation, read on demand (the conversation screen). */
    val messagesOf: (Conversation) -> List<LoRaMessage>,
    /** Display name of a node (peer card name, node long name or !id). */
    val nodeTitle: (Long) -> String,
    val isLinked: (Long) -> Boolean,
    val channel: (Int) -> ChannelInfo?,
    /** Sends a LoRa message; returns the error, null on success. */
    val send: (text: String, conversation: Conversation, encrypted: Boolean) -> Throwable?,
    /** Links a scanned / pasted card; null = not a card. */
    val linkCard: (String) -> PeerCard?,
) {
    val isReady: Boolean get() = clientState == ClientState.Ready
}

sealed interface LoRaEvent {
    data object Opened : LoRaEvent
    data object StartScan : LoRaEvent
    data object StopScan : LoRaEvent
    data class Connect(val radio: DiscoveredRadio) : LoRaEvent
    data object Reconnect : LoRaEvent
    data object Disconnect : LoRaEvent
    data object Forget : LoRaEvent
    data class Unlink(val node: Long) : LoRaEvent
}

fun aLoRaState(
    clientState: ClientState = ClientState.Disconnected(null),
    bluetoothProblem: BluetoothProblem? = null,
    rememberedDeviceName: String? = null,
    radios: List<DiscoveredRadio> = emptyList(),
    nodes: List<MeshNode> = emptyList(),
    peers: List<LabPeer> = emptyList(),
    conversations: List<ConversationSummary> = emptyList(),
    myNode: MeshNode? = null,
    messages: List<LoRaMessage> = emptyList(),
) = LoRaState(
    clientState = clientState,
    bluetoothProblem = bluetoothProblem,
    hasRememberedDevice = rememberedDeviceName != null,
    rememberedDeviceName = rememberedDeviceName,
    myNode = myNode,
    region = if (clientState == ClientState.Ready) "EU_868" else null,
    modemPreset = if (clientState == ClientState.Ready) "LONG_FAST" else null,
    firmware = if (clientState == ClientState.Ready) "2.7.26" else null,
    battery = 80,
    bleRssi = -60,
    lastEvent = null,
    channels = listOf(ChannelInfo(0, "", "PRIMARY", 1)),
    conversations = conversations,
    nodes = nodes,
    peers = peers,
    radios = radios,
    scanning = true,
    myCard = null,
    eventSink = {},
    messagesOf = { c -> messages.filter { it.conversation == c } },
    nodeTitle = { MeshNode.userId(it) },
    isLinked = { false },
    channel = { i -> if (i == 0) ChannelInfo(0, "", "PRIMARY", 1) else null },
    send = { _, _, _ -> null },
    linkCard = { null },
)
