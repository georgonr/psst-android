/*
 * PSST (D99): produces the LoRa UI state from the app-wide LoRa manager. Recomputed on every change of the manager
 * (client, nodes, messages, peers, scan results — the scan list itself is throttled to ≤ 2 updates/s).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.zacsweers.metro.Inject
import io.element.android.features.lora.impl.LoRaManager
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.MeshNode

@Inject
class LoRaPresenter(
    private val manager: LoRaManager,
) : Presenter<LoRaState> {
    @Composable
    override fun present(): LoRaState {
        val revision by manager.revision.collectAsState()
        return remember(revision) { snapshot() }
    }

    private fun handle(event: LoRaEvent) {
        when (event) {
            LoRaEvent.Opened -> manager.reconnectIfNeeded()
            LoRaEvent.StartScan -> manager.startScan()
            LoRaEvent.StopScan -> manager.stopScan()
            is LoRaEvent.Connect -> manager.connect(event.radio)
            LoRaEvent.Reconnect -> manager.reconnectIfNeeded()
            LoRaEvent.Disconnect -> manager.disconnect()
            LoRaEvent.Forget -> manager.forgetDevice()
            is LoRaEvent.Unlink -> manager.unlink(event.node)
        }
    }

    private fun nodeTitle(node: Long): String {
        val peer = manager.client.peer(node)
        if (peer != null) return peer.card.name.ifEmpty { peer.card.matrixUserId ?: MeshNode.userId(node) }
        return manager.client.node(node)?.displayName ?: MeshNode.userId(node)
    }

    private fun snapshot(): LoRaState {
        val client = manager.client
        val labState = client.labState
        val me = client.myNodeNum
        val channels = client.channels.values.sortedBy { it.index }
        val conversations = manager.conversations()
        val channelConversations = (channels.map { Conversation.Channel(it.index) }.ifEmpty { listOf(Conversation.Channel(0)) }) +
            conversations.filterIsInstance<Conversation.Channel>().filter { c -> channels.none { it.index == c.index } }
        val summaries = (channelConversations + conversations.filterIsInstance<Conversation.Direct>()).map { c ->
            ConversationSummary(
                conversation = c,
                title = when (c) {
                    is Conversation.Channel -> client.channels[c.index]?.name?.ifEmpty { null }
                    is Conversation.Direct -> nodeTitle(c.node)
                },
                lastText = labState.messages.lastOrNull { it.conversation == c }?.text,
                linked = c is Conversation.Direct && client.peer(c.node) != null,
            )
        }
        return LoRaState(
            clientState = client.state,
            bluetoothProblem = manager.bluetoothProblem(),
            hasRememberedDevice = manager.hasRememberedDevice,
            rememberedDeviceName = manager.rememberedDeviceName,
            myNode = client.myNode,
            region = client.region,
            modemPreset = client.modemPreset,
            firmware = client.firmwareVersion,
            battery = manager.battery,
            bleRssi = manager.bleRssi,
            lastEvent = client.lastEvent,
            channels = channels,
            conversations = summaries,
            nodes = labState.nodes.values.filter { it.num != me }.sortedByDescending { it.lastHeard ?: 0 },
            peers = manager.peers(),
            radios = manager.radios,
            scanning = manager.scanning,
            myCard = manager.myCard(),
            eventSink = ::handle,
            messagesOf = { c -> client.messages(c) },
            nodeTitle = ::nodeTitle,
            isLinked = manager::isLinked,
            channel = { i -> client.channels[i] },
            send = { text, c, encrypted -> runCatching { manager.send(text, c, encrypted) }.exceptionOrNull() },
            linkCard = manager::linkScanned,
        )
    }
}
