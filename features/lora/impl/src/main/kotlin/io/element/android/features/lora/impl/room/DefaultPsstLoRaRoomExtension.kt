/*
 * PSST (LORA-CORE): LoRa in a psst room (SPEC §3–§6).
 *
 * - Timeline: LoRa messages of the room (stored locally, never on Matrix) are interleaved by time into the Matrix
 *   timeline (TimelinePresenter); each has a "📡 LoRa" label (+ status for own ones, "Send again" when not delivered).
 *   Card / channel events are replaced by one compact line. Rule for "🌐 Internet": only in rooms that have a LoRa link
 *   (DM with a known card, or a room linked to a channel), every Matrix message shows "🌐 Internet" next to its time;
 *   rooms without a link show no labels (nothing to tell apart).
 * - Composer: offline + radio ready + LoRa link → banner "Nie ste pripojení k internetu. Poslať cez 📡 LoRa?" with
 *   "Poslať cez LoRa"; while that holds, the send button sends via LoRa. "Len LoRa" (per room, local) → always via
 *   LoRa, never via Matrix; attachments / voice are disabled. The byte counter blocks texts longer than the radio takes.
 * - Room details: "Len LoRa" switch, link status, "Vytvoriť súkromný LoRa kanál".
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.room

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.lora.api.PsstLoRaRoomExtension
import io.element.android.features.lora.api.PsstLoRaSendResult
import io.element.android.features.lora.api.PsstLoRaStatus
import io.element.android.features.lora.api.PsstLoRaTimelineMessage
import io.element.android.features.lora.impl.ChannelError
import io.element.android.features.lora.impl.LoRaSession
import io.element.android.features.lora.impl.R
import io.element.android.features.lora.impl.ui.signalText
import io.element.android.features.networkmonitor.api.NetworkMonitor
import io.element.android.features.networkmonitor.api.NetworkStatus
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.components.preferences.PreferenceSwitch
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.psstcore.LoRaMessageStatus
import io.element.android.libraries.psstcore.PsstLoRaEvents
import io.element.android.libraries.psstcore.Utf8
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@ContributesBinding(RoomScope::class)
@Inject
class DefaultPsstLoRaRoomExtension(
    private val room: JoinedRoom,
    private val session: LoRaSession,
    private val networkMonitor: NetworkMonitor,
    @ApplicationContext private val context: android.content.Context,
) : PsstLoRaRoomExtension {
    private val roomId = room.roomId.value

    override val timelineMessages: Flow<List<PsstLoRaTimelineMessage>> = session.state
        .map { s -> s.messages.filter { it.roomId == roomId } }
        .distinctUntilChanged()
        .map { list ->
            list.map { m ->
                PsstLoRaTimelineMessage(
                    id = m.id,
                    isMine = m.outgoing,
                    senderName = if (m.outgoing) null else m.senderUserId?.let { memberName(it) } ?: m.senderName,
                    text = m.text,
                    timestampMs = m.timestampMs,
                    status = when (m.status) {
                        LoRaMessageStatus.Sending -> PsstLoRaStatus.Sending
                        LoRaMessageStatus.Sent -> PsstLoRaStatus.Sent
                        LoRaMessageStatus.Delivered -> PsstLoRaStatus.Delivered
                        LoRaMessageStatus.NotDelivered -> PsstLoRaStatus.NotDelivered
                        LoRaMessageStatus.Received -> null
                    },
                    snr = m.snr,
                    rssi = m.rssi,
                )
            }
        }
        // opening a DM sends this phone's card there (if it has not got the current one)
        .onStart { session.onDmOpened(room.roomId, room.info()) }

    override val hasLink: Flow<Boolean> = session.state.map { it.hasLink(roomId) }.distinctUntilChanged()

    override val isLoRaOnly: Flow<Boolean> = session.state.map { roomId in it.loraOnlyRooms }.distinctUntilChanged()

    private suspend fun memberName(userId: String): String? =
        runCatching { room.getUpdatedMember(io.element.android.libraries.matrix.api.core.UserId(userId)).getOrNull()?.displayName }.getOrNull()

    override suspend fun timelineLine(eventJson: String?, senderId: String, timestampMs: Long): String? {
        if (!PsstLoRaEvents.mayContainLoRaKey(eventJson)) return null
        val encrypted = room.info().isEncrypted == true
        PsstLoRaEvents.parseCard(eventJson)?.let { card ->
            session.onCard(room.roomId, encrypted, card, senderId, timestampMs)
            return context.getString(R.string.psst_lora_contact_linked)
        }
        PsstLoRaEvents.parseChannel(eventJson)?.let { channel ->
            session.onChannel(room.roomId, encrypted, channel, senderId)
            return context.getString(R.string.psst_lora_channel_linked, channel.name)
        }
        return null
    }

    private enum class Mode { None, OfflineOffer, LoRaOnly }

    private fun mode(): Mode {
        val s = session.state.value
        return when {
            roomId in s.loraOnlyRooms -> Mode.LoRaOnly
            networkMonitor.connectivity.value == NetworkStatus.Disconnected && session.radio.value.isReady && s.hasLink(roomId) -> Mode.OfflineOffer
            else -> Mode.None
        }
    }

    override suspend fun interceptSend(text: String): PsstLoRaSendResult {
        val mode = mode()
        if (mode == Mode.None) return PsstLoRaSendResult.NotHandled
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return PsstLoRaSendResult.Blocked
        if (!session.radio.value.isReady || !session.state.value.hasLink(roomId)) return PsstLoRaSendResult.Blocked
        if (Utf8.byteLength(trimmed) > session.maxBytes(roomId)) return PsstLoRaSendResult.Blocked
        return if (session.sendInRoom(roomId, trimmed)) PsstLoRaSendResult.SentViaLoRa else PsstLoRaSendResult.Blocked
    }

    override fun resend(messageId: String) = session.resend(messageId)

    @Composable
    override fun ComposerBar(composerText: String, onSendViaLoRa: () -> Unit, modifier: Modifier) {
        val state by session.state.collectAsState()
        val radio by session.radio.collectAsState()
        val connectivity by networkMonitor.connectivity.collectAsState()
        val linked = state.hasLink(roomId)
        val loraOnly = roomId in state.loraOnlyRooms
        val offlineOffer = !loraOnly && connectivity == NetworkStatus.Disconnected && radio.isReady && linked
        if (!loraOnly && !offlineOffer) return
        val max = session.maxBytes(roomId)
        val used = Utf8.byteLength(composerText.trim())
        val tooLong = used > max
        Column(
            modifier = modifier
                .fillMaxWidth()
                .background(ElementTheme.colors.bgSubtleSecondary)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (offlineOffer) {
                Text(stringResource(R.string.psst_lora_offline_offer), style = ElementTheme.typography.fontBodyMdRegular)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val status = buildString {
                    if (loraOnly) append("📡 ").append(stringResource(R.string.psst_lora_only))
                    if (loraOnly && !radio.isReady) append(" · ").append(stringResource(R.string.psst_lora_state_disconnected))
                    if (loraOnly && radio.isReady && !linked) append(" · —")
                    if (isNotEmpty()) append("  ")
                    append("$used/$max B")
                }
                Text(
                    text = status,
                    modifier = Modifier.weight(1f),
                    style = ElementTheme.typography.fontBodySmMedium,
                    color = if (tooLong) ElementTheme.colors.textCriticalPrimary else ElementTheme.colors.textSecondary,
                )
                if (offlineOffer) {
                    Button(
                        text = stringResource(R.string.psst_lora_send_via_lora),
                        size = ButtonSize.Small,
                        enabled = used > 0 && !tooLong,
                        onClick = onSendViaLoRa,
                    )
                }
            }
            if (tooLong) {
                Text(
                    stringResource(R.string.psst_lora_too_long, used, max),
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = ElementTheme.colors.textCriticalPrimary,
                )
            }
        }
    }

    @Composable
    override fun Settings() {
        val info by room.roomInfoFlow.collectAsState()
        if (info.isEncrypted != true) return
        val state by session.state.collectAsState()
        val radio by session.radio.collectAsState()
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<ChannelError?>(null) }
        val contact = state.contactInRoom(roomId)
        val channel = state.channels[roomId]
        PreferenceCategory(title = stringResource(R.string.psst_lora_title)) {
            if (contact != null) {
                ListItem { Text(stringResource(R.string.psst_lora_contact_linked)) }
            }
            if (channel != null) {
                ListItem { Text(stringResource(R.string.psst_lora_channel_linked, channel.name)) }
            }
            if (contact != null || channel != null) {
                PreferenceSwitch(
                    title = stringResource(R.string.psst_lora_only),
                    subtitle = stringResource(R.string.psst_lora_only_sub),
                    isChecked = roomId in state.loraOnlyRooms,
                    onCheckedChange = { session.setLoRaOnly(room.roomId, it) },
                )
            }
            if (channel == null) {
                ListItem(
                    enabled = radio.isReady && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            error = session.createPrivateChannel(room.roomId, info.name ?: info.rawName.orEmpty(), info.isEncrypted == true)
                            busy = false
                        }
                    },
                ) { Text(stringResource(R.string.psst_lora_create_private)) }
            }
        }
        error?.let { e ->
            ErrorDialog(
                title = stringResource(R.string.psst_lora_title),
                content = when (e) {
                    ChannelError.NoFreeSlot -> stringResource(R.string.psst_lora_no_slot)
                    ChannelError.NoRadio -> stringResource(R.string.psst_lora_state_disconnected)
                    ChannelError.NotEncrypted, ChannelError.Failed -> stringResource(io.element.android.libraries.ui.strings.CommonStrings.error_unknown)
                },
                onSubmit = { error = null },
            )
        }
    }

    @Composable
    override fun TimelineMessage(message: PsstLoRaTimelineMessage, modifier: Modifier) {
        val time = remember(message.timestampMs) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.timestampMs)) }
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = if (message.isMine) Arrangement.End else Arrangement.Start,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (message.isMine) ElementTheme.colors.bgAccentSubtle else ElementTheme.colors.bgSubtleSecondary)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                message.senderName?.let {
                    Text(it, style = ElementTheme.typography.fontBodySmMedium, color = ElementTheme.colors.textPrimary)
                }
                Text(message.text, style = ElementTheme.typography.fontBodyLgRegular, color = ElementTheme.colors.textPrimary)
                val footer = buildList {
                    add(stringResource(R.string.psst_lora_label_lora))
                    message.status?.let {
                        add(
                            stringResource(
                                when (it) {
                                    PsstLoRaStatus.Sending -> R.string.psst_lora_status_sending
                                    PsstLoRaStatus.Sent -> R.string.psst_lora_status_sent
                                    PsstLoRaStatus.Delivered -> R.string.psst_lora_status_delivered
                                    PsstLoRaStatus.NotDelivered -> R.string.psst_lora_status_not_delivered
                                }
                            )
                        )
                    }
                    signalText(message.rssi, message.snr)?.let(::add)
                    add(time)
                }
                Text(
                    footer.joinToString(" · "),
                    style = ElementTheme.typography.fontBodyXsRegular,
                    color = if (message.status == PsstLoRaStatus.NotDelivered) ElementTheme.colors.textCriticalPrimary else ElementTheme.colors.textSecondary,
                )
                if (message.status == PsstLoRaStatus.NotDelivered) {
                    TextButton(text = stringResource(R.string.psst_lora_resend), size = ButtonSize.Small, onClick = { resend(message.id) })
                }
            }
        }
    }

    @Composable
    override fun InternetLabel(modifier: Modifier) {
        Text(
            stringResource(R.string.psst_lora_label_internet),
            modifier = modifier,
            style = ElementTheme.typography.fontBodyXsRegular,
            color = ElementTheme.colors.textSecondary,
        )
    }
}
