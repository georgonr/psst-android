/*
 * PSST (LORA-CORE): LoRa for one psst account (session scope) — SPEC §3–§6.
 *
 * - Cards: when the radio is ready, this phone's card (radio pubkey + advert name + mxid) goes into every encrypted DM
 *   (exactly one other joined member) that has not got a card with the CURRENT pubkey yet — max 30 rooms per run,
 *   most recent first — and into a DM when it is opened. Cards of others arrive through the room timeline
 *   (PsstLoRaRoomExtension.timelineLine) and, once accepted, are added to the radio as contacts (also re-added on
 *   every connect when missing on the radio).
 * - Channels: private channels created from a room (16 random bytes) or received in a room are put into a radio slot
 *   and linked to the room; secrets stay in the app-private per-account store.
 * - Messages: incoming direct / channel messages are routed to the linked psst room (or "Other LoRa messages"),
 *   stored locally (never posted to Matrix) and notified while the app is in the background.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.lora.api.PsstLoRaService
import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.room.psst.PsstRoomSettingsService
import io.element.android.libraries.psstcore.ChannelText
import io.element.android.libraries.psstcore.CoreEvent
import io.element.android.libraries.psstcore.DeliveryTracker
import io.element.android.libraries.psstcore.Frame
import io.element.android.libraries.psstcore.Hex
import io.element.android.libraries.psstcore.LinkedChannel
import io.element.android.libraries.psstcore.LoRaAccountState
import io.element.android.libraries.psstcore.LoRaAccountStore
import io.element.android.libraries.psstcore.LoRaEventRules
import io.element.android.libraries.psstcore.LoRaMessageStatus
import io.element.android.libraries.psstcore.MeshCoreCard
import io.element.android.libraries.psstcore.MeshCoreChannel
import io.element.android.libraries.psstcore.PsstChannels
import io.element.android.libraries.psstcore.PsstCoreProtocol
import io.element.android.libraries.psstcore.PsstLoRaContact
import io.element.android.libraries.psstcore.PsstLoRaEvents
import io.element.android.libraries.psstcore.SendOutcome
import io.element.android.libraries.psstcore.SlotChoice
import io.element.android.libraries.psstcore.StoredLoRaMessage
import io.element.android.libraries.psstcore.Utf8
import io.element.android.services.appnavstate.api.AppForegroundStateService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.security.SecureRandom
import java.util.UUID

/** Why creating / joining a channel failed. */
enum class ChannelError { NoRadio, NoFreeSlot, NotEncrypted, Failed }

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
@Inject
class LoRaSession(
    @ApplicationContext private val context: Context,
    @SessionCoroutineScope private val scope: CoroutineScope,
    private val matrixClient: MatrixClient,
    private val manager: LoRaManager,
    private val roomSettingsService: PsstRoomSettingsService,
    private val appForegroundStateService: AppForegroundStateService,
    private val deepLinkCreator: DeepLinkCreator,
) : PsstLoRaService {
    private val me = matrixClient.sessionId.value
    private val store = LoRaAccountStore(LoRaManager.accountFile(context, me))
    private val _state = MutableStateFlow(LoRaAccountState())
    val state: StateFlow<LoRaAccountState> = _state.asStateFlow()
    private val tracker = DeliveryTracker<String>()
    private val cardMutex = Mutex()
    private val channelMutex = Mutex()
    private var started = false

    val radio: StateFlow<RadioState> get() = manager.state

    private fun update(f: (LoRaAccountState) -> LoRaAccountState) {
        _state.value = store.update(f)
    }

    override fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        manager.activeSessionId = me
        scope.launch(Dispatchers.IO) {
            _state.value = store.load()
            // a message still "sending" when the app died never got its confirmation
            update { s -> s.copy(messages = s.messages.map { if (it.status == LoRaMessageStatus.Sending) it.copy(status = LoRaMessageStatus.NotDelivered) else it }) }
            manager.ensureStarted()
            manager.state.map { it.isReady to it.snapshot.selfInfo?.publicKeyHex }.distinctUntilChanged()
                .onEach { (ready, pubkey) -> if (ready && pubkey != null) onRadioReady() }
                .launchIn(scope)
            manager.client.events.onEach(::onCoreEvent).launchIn(scope)
            while (true) {
                delay(1_000)
                tracker.expire().forEach { id ->
                    update { s -> s.updateMessage(id) { if (it.status == LoRaMessageStatus.Sent) it.copy(status = LoRaMessageStatus.NotDelivered) else it } }
                }
            }
        }
    }

    // MARK: migration notice (§9)

    @Composable
    override fun MigrationNotice() {
        val pending by manager.migrationPending.collectAsState()
        if (!pending) return
        ErrorDialog(
            title = stringResource(R.string.psst_lora_migration_title),
            content = stringResource(R.string.psst_lora_migration_body),
            submitText = stringResource(R.string.psst_lora_got_it),
            onSubmit = manager::acknowledgeMigration,
        )
    }

    // MARK: radio ready

    private suspend fun onRadioReady() {
        manager.activeSessionId = me
        readdContacts()
        applyLinkedChannels()
        sendCardsToRecentDms()
    }

    private suspend fun readdContacts() {
        val onRadio = manager.state.value.snapshot.contacts.map { it.publicKeyHex }.toSet()
        for (c in _state.value.contacts.values) {
            if (c.pubkeyHex !in onRadio) manager.client.addContact(Hex.decode(c.pubkeyHex), c.name)
        }
    }

    private suspend fun applyLinkedChannels() {
        for (link in _state.value.channels.values) putChannelOnRadio(link.name, Hex.decode(link.secretHex))
    }

    /** Puts a channel into a radio slot (reusing a slot with the same secret). Null when the radio is not ready. */
    private suspend fun putChannelOnRadio(name: String, secret: ByteArray): SlotChoice? = channelMutex.withLock {
        if (!manager.state.value.isReady) return null
        val choice = PsstChannels.chooseSlot(manager.state.value.snapshot.channels, secret)
        when (choice) {
            is SlotChoice.Existing -> Unit
            is SlotChoice.Free -> if (!manager.client.setChannel(choice.index, name, secret)) return SlotChoice.NoFreeSlot
            SlotChoice.NoFreeSlot -> Timber.tag(TAG).w("channel set: no free slot")
        }
        return choice
    }

    private fun isEligibleDm(info: RoomInfo): Boolean = info.isDirect && info.isEncrypted == true && info.joinedMembersCount == 2L

    private suspend fun sendCardsToRecentDms() {
        val summaries = withTimeoutOrNull(15_000) { matrixClient.roomListService.allRooms.summaries.first { it.isNotEmpty() } } ?: return
        val dms = summaries.filter { isEligibleDm(it.info) }.sortedByDescending { it.latestEventTimestamp ?: 0L }.take(MAX_CARDS_PER_RUN)
        for (dm in dms) sendCardIfNeeded(dm.roomId, dm.info)
    }

    /** A DM was opened (room extension): send the card there if it has not got the current one. */
    fun onDmOpened(roomId: RoomId, info: RoomInfo) {
        if (!isEligibleDm(info)) return
        scope.launch { sendCardIfNeeded(roomId, info) }
    }

    private suspend fun sendCardIfNeeded(roomId: RoomId, info: RoomInfo) = cardMutex.withLock {
        val self = manager.state.value.takeIf { it.isReady }?.snapshot?.selfInfo ?: return@withLock
        if (!isEligibleDm(info)) return@withLock
        if (_state.value.cardsSent[roomId.value] == self.publicKeyHex) return@withLock
        val content = PsstLoRaEvents.cardContent(MeshCoreCard(self.publicKeyHex, Utf8.truncate(self.name, PsstCoreProtocol.MAX_NAME_BYTES), me))
        roomSettingsService.sendRawMessage(roomId, content)
            .onSuccess {
                update { it.copy(cardsSent = it.cardsSent + (roomId.value to self.publicKeyHex)) }
                Timber.tag(TAG).i("card sent: room=${roomId.value.take(8)}… pubkey=${self.publicKeyHex.take(8)}…")
            }
            .onFailure { Timber.tag(TAG).w("card not sent: ${it.javaClass.simpleName}") }
    }

    // MARK: timeline intake (§3, §5)

    /** A card seen in a room timeline. */
    suspend fun onCard(roomId: RoomId, roomEncrypted: Boolean, card: MeshCoreCard, sender: String, originServerTs: Long) {
        val known = _state.value.contacts[card.userId]
        if (!LoRaEventRules.acceptCard(card, sender, me, roomEncrypted, originServerTs, known?.cardTs)) return
        if (known?.pubkeyHex == card.pubkeyHex && known.name == card.name && known.roomId == roomId.value) {
            update { it.copy(contacts = it.contacts + (card.userId to known.copy(cardTs = originServerTs))) }
            return
        }
        withContext(Dispatchers.IO) {
            update { it.copy(contacts = it.contacts + (card.userId to PsstLoRaContact(card.userId, card.pubkeyHex, card.name, roomId.value, originServerTs))) }
        }
        Timber.tag(TAG).i("card accepted: pubkey=${card.pubkeyHex.take(8)}… room=${roomId.value.take(8)}…")
        if (manager.state.value.isReady) {
            manager.client.addContact(Hex.decode(card.pubkeyHex), card.name)
        }
    }

    /** A channel share seen in a room timeline. */
    suspend fun onChannel(roomId: RoomId, roomEncrypted: Boolean, channel: MeshCoreChannel, sender: String) {
        if (!LoRaEventRules.acceptChannel(channel, sender, me, roomEncrypted)) return
        val s = _state.value
        if (channel.secretHex in s.removedChannelSecrets) return
        if (s.channels[roomId.value]?.secretHex == channel.secretHex) return
        withContext(Dispatchers.IO) {
            update { it.copy(channels = it.channels + (roomId.value to LinkedChannel(roomId.value, channel.name, channel.secretHex))) }
        }
        Timber.tag(TAG).i("channel share accepted: room=${roomId.value.take(8)}…")
        putChannelOnRadio(channel.name, Hex.decode(channel.secretHex))
    }

    // MARK: channels

    suspend fun createPrivateChannel(roomId: RoomId, roomName: String, roomEncrypted: Boolean): ChannelError? {
        if (!roomEncrypted) return ChannelError.NotEncrypted
        if (!manager.state.value.isReady) return ChannelError.NoRadio
        val secret = ByteArray(PsstCoreProtocol.CHANNEL_SECRET_SIZE).also { SecureRandom().nextBytes(it) }
        val name = PsstChannels.privateChannelName(roomName)
        when (putChannelOnRadio(name, secret)) {
            null -> return ChannelError.NoRadio
            SlotChoice.NoFreeSlot -> return ChannelError.NoFreeSlot
            else -> Unit
        }
        val secretHex = Hex.encode(secret)
        update { it.copy(channels = it.channels + (roomId.value to LinkedChannel(roomId.value, name, secretHex, createdHere = true))) }
        return roomSettingsService.sendRawMessage(roomId, PsstLoRaEvents.channelContent(MeshCoreChannel(name, secretHex)))
            .fold(
                onSuccess = {
                    Timber.tag(TAG).i("private channel created and shared: room=${roomId.value.take(8)}…")
                    null
                },
                onFailure = { ChannelError.Failed },
            )
    }

    suspend fun joinPublic(): ChannelError? = joinOpenChannel(PsstChannels.PUBLIC_NAME, PsstChannels.publicSecret)

    suspend fun joinHashtag(input: String): ChannelError? {
        val name = PsstChannels.normalizeHashtag(input) ?: return ChannelError.Failed
        return joinOpenChannel(name, PsstChannels.hashtagSecret(name))
    }

    private suspend fun joinOpenChannel(name: String, secret: ByteArray): ChannelError? {
        update { it.copy(removedChannelSecrets = it.removedChannelSecrets - Hex.encode(secret)) }
        return when (putChannelOnRadio(name, secret)) {
            null -> ChannelError.NoRadio
            SlotChoice.NoFreeSlot -> ChannelError.NoFreeSlot
            else -> null
        }
    }

    suspend fun removeChannel(index: Int) {
        val slot = manager.state.value.snapshot.channels.firstOrNull { it.index == index } ?: return
        if (!manager.client.clearChannel(index)) return
        val hex = slot.secretHex
        update { s ->
            s.copy(
                channels = s.channels.filterValues { it.secretHex != hex },
                removedChannelSecrets = s.removedChannelSecrets + hex,
            )
        }
    }

    fun setLoRaOnly(roomId: RoomId, on: Boolean) = scope.launch(Dispatchers.IO) {
        update { it.copy(loraOnlyRooms = if (on) it.loraOnlyRooms + roomId.value else it.loraOnlyRooms - roomId.value) }
    }

    // MARK: sending

    /** Max UTF-8 bytes a text may have in [roomId] (direct: MAX_TEXT_LEN; channel: minus "<node name>: "). */
    fun maxBytes(roomId: String): Int {
        val s = _state.value
        if (s.contactInRoom(roomId) != null) return PsstCoreProtocol.MAX_TEXT_LEN
        val nodeName = manager.state.value.snapshot.selfInfo?.name.orEmpty()
        return ChannelText.maxTextBytes(nodeName)
    }

    /** Sends [text] via LoRa into [roomId] (DM with a card, else the linked channel). False when nothing to send to. */
    suspend fun sendInRoom(roomId: String, text: String): Boolean {
        val s = _state.value
        val contact = s.contactInRoom(roomId)
        if (contact != null) {
            val m = StoredLoRaMessage(
                id = UUID.randomUUID().toString(),
                roomId = roomId,
                outgoing = true,
                text = text,
                timestampMs = System.currentTimeMillis(),
                status = LoRaMessageStatus.Sending,
                targetPubkeyHex = contact.pubkeyHex,
            )
            update { it.withMessage(m) }
            sendDirect(m.id, contact.pubkeyHex, text)
            return true
        }
        val link = s.channels[roomId] ?: return false
        return sendToChannel(roomId, null, link.secretHex, text)
    }

    private suspend fun sendDirect(id: String, pubkeyHex: String, text: String) {
        Timber.tag(TAG).i("message sent: direct to=${pubkeyHex.take(8)}… bytes=${Utf8.byteLength(text)}")
        when (val outcome = manager.client.sendDirect(Hex.decode(pubkeyHex), text)) {
            is SendOutcome.Sent -> {
                tracker.expect(outcome.expectedAck, id, outcome.estTimeoutMs)
                update { s -> s.updateMessage(id) { it.copy(status = LoRaMessageStatus.Sent) } }
            }
            is SendOutcome.Failed -> update { s -> s.updateMessage(id) { it.copy(status = LoRaMessageStatus.NotDelivered) } }
        }
    }

    /** Channel message into a linked room ([roomId]) or a public / hashtag channel of the LoRa screen ([conversationKey]). */
    suspend fun sendToChannel(roomId: String?, conversationKey: String?, secretHex: String, text: String): Boolean {
        val slot = manager.state.value.snapshot.channels.firstOrNull { !it.isEmpty && it.secretHex == secretHex } ?: return false
        val m = StoredLoRaMessage(
            id = UUID.randomUUID().toString(),
            roomId = roomId,
            conversationKey = conversationKey,
            outgoing = true,
            text = text,
            timestampMs = System.currentTimeMillis(),
            status = LoRaMessageStatus.Sending,
            channelSecretHex = secretHex,
        )
        update { it.withMessage(m) }
        Timber.tag(TAG).i("message sent: channel idx=${slot.index} bytes=${Utf8.byteLength(text)}")
        val ok = manager.client.sendChannel(slot.index, text)
        update { s -> s.updateMessage(m.id) { it.copy(status = if (ok) LoRaMessageStatus.Sent else LoRaMessageStatus.NotDelivered) } }
        return true
    }

    fun resend(messageId: String) {
        val m = _state.value.messages.firstOrNull { it.id == messageId && it.outgoing && it.status == LoRaMessageStatus.NotDelivered } ?: return
        scope.launch {
            update { s -> s.updateMessage(m.id) { it.copy(status = LoRaMessageStatus.Sending, timestampMs = System.currentTimeMillis()) } }
            when {
                m.targetPubkeyHex != null -> sendDirect(m.id, m.targetPubkeyHex!!, m.text)
                m.channelSecretHex != null -> {
                    val slot = manager.state.value.snapshot.channels.firstOrNull { !it.isEmpty && it.secretHex == m.channelSecretHex }
                    val ok = slot != null && manager.client.sendChannel(slot.index, m.text)
                    update { s -> s.updateMessage(m.id) { it.copy(status = if (ok) LoRaMessageStatus.Sent else LoRaMessageStatus.NotDelivered) } }
                }
            }
        }
    }

    // MARK: receiving

    private suspend fun onCoreEvent(event: CoreEvent) {
        if (manager.activeSessionId != me) return
        when (event) {
            is CoreEvent.SendConfirmed -> tracker.confirm(event.ack)?.let { id ->
                update { s -> s.updateMessage(id) { it.copy(status = LoRaMessageStatus.Delivered) } }
            }
            is CoreEvent.MessageReceived -> when (val f = event.frame) {
                is Frame.ContactMessage -> onDirectMessage(f, event.lastRssi)
                is Frame.ChannelMessage -> onChannelMessage(f, event.lastRssi)
                else -> Unit
            }
            CoreEvent.ContactsFull -> Unit
        }
    }

    private suspend fun onDirectMessage(f: Frame.ContactMessage, rssi: Int?) {
        val s = _state.value
        val contact = s.contactByPrefix(f.pubKeyPrefix)
        val radioName = manager.state.value.snapshot.contacts.firstOrNull { it.publicKeyHex.startsWith(f.pubKeyPrefixHex) }?.name
        val m = StoredLoRaMessage(
            id = UUID.randomUUID().toString(),
            roomId = contact?.roomId,
            conversationKey = if (contact == null) "dm:${f.pubKeyPrefixHex}" else null,
            outgoing = false,
            senderUserId = contact?.userId,
            senderName = radioName ?: contact?.name,
            text = f.text,
            timestampMs = System.currentTimeMillis(),
            status = LoRaMessageStatus.Received,
            snr = f.snr,
            rssi = rssi,
            hops = f.pathLen.takeIf { it != PsstCoreProtocol.OUT_PATH_UNKNOWN },
            targetPubkeyHex = null,
        )
        update { it.withMessage(m) }
        Timber.tag(TAG).i("message received: direct from=${f.pubKeyPrefixHex.take(8)}… snr=${f.snr} rssi=$rssi bytes=${Utf8.byteLength(f.text)} psstContact=${contact != null}")
        notify(m, senderLabel = contact?.let { displayNameOf(it.userId) } ?: radioName ?: f.pubKeyPrefixHex.take(8))
    }

    private suspend fun onChannelMessage(f: Frame.ChannelMessage, rssi: Int?) {
        val slot = manager.state.value.snapshot.channels.firstOrNull { it.index == f.channelIndex }
        val secretHex = slot?.secretHex
        val link = secretHex?.let { _state.value.channelBySecret(it) }
        val parts = ChannelText.split(f.text)
        val contact = _state.value.contactByName(parts.senderName)
        val m = StoredLoRaMessage(
            id = UUID.randomUUID().toString(),
            roomId = link?.roomId,
            conversationKey = if (link == null) "ch:${secretHex ?: "idx${f.channelIndex}"}" else null,
            outgoing = false,
            senderUserId = contact?.userId,
            senderName = parts.senderName,
            text = parts.text,
            timestampMs = System.currentTimeMillis(),
            status = LoRaMessageStatus.Received,
            snr = f.snr,
            rssi = rssi,
            hops = f.pathLen.takeIf { it != PsstCoreProtocol.OUT_PATH_UNKNOWN },
            channelSecretHex = secretHex,
        )
        update { it.withMessage(m) }
        Timber.tag(TAG).i("message received: channel idx=${f.channelIndex} snr=${f.snr} rssi=$rssi bytes=${Utf8.byteLength(parts.text)} linked=${link != null}")
        notify(m, senderLabel = contact?.let { displayNameOf(it.userId) } ?: parts.senderName ?: slot?.name.orEmpty())
    }

    suspend fun displayNameOf(userId: String): String =
        runCatching { matrixClient.getProfile(io.element.android.libraries.matrix.api.core.UserId(userId)).getOrNull()?.displayName }.getOrNull()
            ?: userId.removePrefix("@").substringBefore(':')

    // MARK: notification (§4)

    private fun notify(m: StoredLoRaMessage, senderLabel: String) {
        if (appForegroundStateService.isInForeground.value) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, context.getString(R.string.psst_lora_title), NotificationManager.IMPORTANCE_HIGH))
        }
        val link = deepLinkCreator.create(matrixClient.sessionId, m.roomId?.let(::RoomId), null, null)
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            action = Intent.ACTION_VIEW
            data = link.toUri()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } ?: return
        val pending = PendingIntent.getActivity(context, m.id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(io.element.android.libraries.designsystem.R.drawable.ic_notification)
            .setContentTitle("📡 LoRa: $senderLabel")
            .setContentText(m.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(m.text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(context).notify(NOTIFICATION_TAG, (m.roomId ?: m.conversationKey).hashCode(), notification)
    }

    companion object {
        const val TAG = LoRaManager.TAG
        private const val MAX_CARDS_PER_RUN = 30
        private const val CHANNEL_ID = "psst_lora_messages"
        private const val NOTIFICATION_TAG = "psst_lora"
    }
}
