/*
 * PSST (LORA-CORE): state of the LoRa screen (SPEC §7) — device card, contacts in range, channels, other LoRa
 * messages — from the app-wide radio manager and this account's LoRa session.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Inject
import io.element.android.features.lora.impl.ChannelError
import io.element.android.features.lora.impl.LoRaManager
import io.element.android.features.lora.impl.LoRaSession
import io.element.android.features.lora.impl.RadioState
import io.element.android.features.lora.impl.ble.BluetoothProblem
import io.element.android.features.lora.impl.ble.DiscoveredRadio
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstcore.ChannelKind
import io.element.android.libraries.psstcore.PsstChannels
import io.element.android.libraries.psstcore.StoredLoRaMessage
import kotlinx.coroutines.launch

@Immutable
data class ContactRow(
    val publicKeyHex: String,
    val name: String,
    /** -1 = flood / unknown route. */
    val hops: Int,
    val snr: Float?,
    val psstName: String?,
    val lastHeardMs: Long,
)

@Immutable
data class ChannelRow(
    val index: Int,
    val name: String,
    val kind: ChannelKind,
    val secretHex: String,
    val linkedRoomName: String?,
)

@Immutable
data class OtherConversation(
    val key: String,
    val title: String,
    /** Set for public / hashtag channels: messages can be sent from the LoRa screen. */
    val channelSecretHex: String?,
    val isOpenChannel: Boolean,
    val messages: List<StoredLoRaMessage>,
)

sealed interface LoRaEvent {
    data object StartScan : LoRaEvent
    data object StopScan : LoRaEvent
    data class Connect(val radio: DiscoveredRadio) : LoRaEvent
    data object Reconnect : LoRaEvent
    data object Disconnect : LoRaEvent
    data object Forget : LoRaEvent
    data object JoinPublic : LoRaEvent
    data class JoinHashtag(val name: String) : LoRaEvent
    data class RemoveChannel(val index: Int) : LoRaEvent
    data class SendToChannel(val conversationKey: String, val secretHex: String, val text: String) : LoRaEvent
    data class Resend(val messageId: String) : LoRaEvent
    data object DismissError : LoRaEvent
}

@Immutable
data class LoRaState(
    val radio: RadioState,
    val bluetoothProblem: BluetoothProblem?,
    val radios: List<DiscoveredRadio>,
    val scanning: Boolean,
    val contacts: List<ContactRow>,
    val channels: List<ChannelRow>,
    val conversations: List<OtherConversation>,
    val channelError: ChannelError?,
    /** Max bytes of a channel text (MAX_TEXT_LEN minus "<node name>: "). */
    val channelMaxBytes: Int,
    val eventSink: (LoRaEvent) -> Unit,
)

@Inject
class LoRaPresenter(
    private val manager: LoRaManager,
    private val session: LoRaSession,
    private val matrixClient: MatrixClient,
) : Presenter<LoRaState> {
    @Composable
    override fun present(): LoRaState {
        val radio by manager.state.collectAsState()
        val radios by manager.radios.collectAsState()
        val scanning by manager.scanning.collectAsState()
        val account by session.state.collectAsState()
        val scope = rememberCoroutineScope()
        var channelError by remember { mutableStateOf<ChannelError?>(null) }
        val names = remember { mutableStateMapOf<String, String>() }
        val roomNames = remember { mutableStateMapOf<String, String>() }

        LaunchedEffect(account.contacts.keys) {
            for (userId in account.contacts.keys) if (userId !in names) names[userId] = session.displayNameOf(userId)
        }
        LaunchedEffect(account.channels.keys) {
            for (roomId in account.channels.keys) {
                if (roomId in roomNames) continue
                matrixClient.getRoomInfo(RoomId(roomId)).getOrNull()?.let { roomNames[roomId] = it.name ?: it.rawName.orEmpty() }
            }
        }

        fun handle(event: LoRaEvent) {
            when (event) {
                LoRaEvent.StartScan -> manager.startScan()
                LoRaEvent.StopScan -> manager.stopScan()
                is LoRaEvent.Connect -> manager.connect(event.radio)
                LoRaEvent.Reconnect -> manager.reconnectIfRemembered()
                LoRaEvent.Disconnect -> manager.disconnect()
                LoRaEvent.Forget -> manager.forget()
                LoRaEvent.JoinPublic -> scope.launch { channelError = session.joinPublic() }
                is LoRaEvent.JoinHashtag -> scope.launch { channelError = session.joinHashtag(event.name) }
                is LoRaEvent.RemoveChannel -> scope.launch { session.removeChannel(event.index) }
                is LoRaEvent.SendToChannel -> scope.launch { session.sendToChannel(null, event.conversationKey, event.secretHex, event.text) }
                is LoRaEvent.Resend -> session.resend(event.messageId)
                LoRaEvent.DismissError -> channelError = null
            }
        }

        val snapshot = radio.snapshot
        val contactsByKey = account.contacts.values.associateBy { it.pubkeyHex }
        val contacts = snapshot.contacts.map { c ->
            val heard = maxOf(snapshot.heardAtMs[c.publicKeyHex] ?: 0L, c.lastAdvert * 1000)
            val lastSnr = account.messages.lastOrNull { !it.outgoing && it.senderName == c.name && it.snr != null }?.snr
            val psst = contactsByKey[c.publicKeyHex]
            ContactRow(c.publicKeyHex, c.name, c.outPathLen, lastSnr, psst?.let { names[it.userId] ?: it.userId }, heard)
        }.sortedByDescending { it.lastHeardMs }
        val channels = snapshot.channels.filter { !it.isEmpty }.map { slot ->
            val link = account.channelBySecret(slot.secretHex)
            ChannelRow(slot.index, slot.name, PsstChannels.kind(slot), slot.secretHex, link?.let { roomNames[it.roomId] ?: "" })
        }
        val others = account.messages.filter { it.roomId == null && it.conversationKey != null }.groupBy { it.conversationKey!! }
        val openChannelKeys = channels.filter { it.kind == ChannelKind.Public || it.kind == ChannelKind.Hashtag }.map { "ch:${it.secretHex}" }
        val conversationKeys = (openChannelKeys + others.keys).distinct()
        val conversations = conversationKeys.map { key ->
            val msgs = others[key].orEmpty()
            val secret = key.removePrefix("ch:").takeIf { key.startsWith("ch:") }
            val slot = channels.firstOrNull { it.secretHex == secret }
            OtherConversation(
                key = key,
                title = slot?.name ?: msgs.lastOrNull { !it.outgoing }?.senderName ?: key.substringAfter(':').take(12),
                channelSecretHex = secret?.takeIf { slot != null },
                isOpenChannel = slot != null && (slot.kind == ChannelKind.Public || slot.kind == ChannelKind.Hashtag),
                messages = msgs,
            )
        }.sortedByDescending { it.messages.lastOrNull()?.timestampMs ?: 0L }

        return LoRaState(
            radio = radio,
            bluetoothProblem = manager.bluetoothProblem(),
            radios = radios,
            scanning = scanning,
            contacts = contacts,
            channels = channels,
            conversations = conversations,
            channelError = channelError,
            channelMaxBytes = io.element.android.libraries.psstcore.ChannelText.maxTextBytes(snapshot.selfInfo?.name.orEmpty()),
            eventSink = ::handle,
        )
    }
}
