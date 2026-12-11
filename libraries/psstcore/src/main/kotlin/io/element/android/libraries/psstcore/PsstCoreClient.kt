/*
 * PSST (LORA-CORE): the companion client — one request in flight at a time (a queue: callers suspend on a mutex),
 * 5 s timeout per response frame, pushes (codes ≥ 0x80) handled whenever they arrive. Transport-agnostic: the app
 * gives it a `write` (one BLE write = one frame) and feeds every notification to [onFrame].
 *
 * Connect sequence (SPEC §1): APP_START → SELF_INFO, DEVICE_QUERY → DEVICE_INFO, SET_DEVICE_TIME, GET_BATT_AND_STORAGE,
 * GET_CONTACTS, GET_CHANNEL 0…N until ERR, then SYNC_NEXT_MESSAGE until NO_MORE_MESSAGES (also on MSG_WAITING).
 *
 * Log lines never contain message text, keys, channel secrets or the PIN (only lengths / 4-byte key prefixes).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

data class CoreSnapshot(
    val selfInfo: SelfInfo? = null,
    val deviceInfo: DeviceInfo? = null,
    val batteryMilliVolts: Int? = null,
    val contacts: List<RadioContact> = emptyList(),
    val channels: List<ChannelSlot> = emptyList(),
    val lastRssi: Int? = null,
    val lastSnr: Float? = null,
    /** pubkey hex → last time (epoch ms) this app saw an advert / path update / message of that contact. */
    val heardAtMs: Map<String, Long> = emptyMap(),
)

sealed interface CoreEvent {
    /** A [Frame.ContactMessage] or [Frame.ChannelMessage] taken from the radio's queue. */
    data class MessageReceived(val frame: Frame, val lastRssi: Int?) : CoreEvent

    data class SendConfirmed(val ack: Long, val roundTripMs: Long) : CoreEvent

    data object ContactsFull : CoreEvent
}

sealed interface SendOutcome {
    data class Sent(val expectedAck: Long, val estTimeoutMs: Long, val flood: Boolean) : SendOutcome

    data class Failed(val errCode: Int?) : SendOutcome
}

class PsstCoreClient(
    private val scope: CoroutineScope,
    private val write: suspend (ByteArray) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val responseTimeoutMs: Long = PsstCoreProtocol.RESPONSE_TIMEOUT_MS,
    private val log: (String) -> Unit = {},
) {
    private sealed interface Step<out T> {
        data class Done<T>(val value: T) : Step<T>

        data object Continue : Step<Nothing>
    }

    private val queue = Mutex()
    private val responses = Channel<Frame>(Channel.UNLIMITED)
    private val _snapshot = MutableStateFlow(CoreSnapshot())
    val snapshot: StateFlow<CoreSnapshot> = _snapshot.asStateFlow()
    private val _events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<CoreEvent> = _events.asSharedFlow()
    private val draining = AtomicBoolean(false)

    @Volatile private var drainRequested = false

    /** Every frame the radio notifies. */
    fun onFrame(bytes: ByteArray) {
        val frame = FrameDecoder.decode(bytes)
        if (frame.isPush) handlePush(frame) else responses.trySend(frame)
    }

    /** Forget everything learnt from the radio (link lost). */
    fun reset() {
        while (responses.tryReceive().isSuccess) Unit
        _snapshot.value = CoreSnapshot()
    }

    private suspend fun <T> exchange(name: String, command: ByteArray, step: (Frame) -> Step<T>): T? {
        queue.lock()
        try {
            // answers of an earlier request that timed out must not be taken for this one
            while (responses.tryReceive().isSuccess) Unit
            if (!write(command)) {
                log("$name: write failed")
                return null
            }
            while (true) {
                val frame = withTimeoutOrNull(responseTimeoutMs) { responses.receive() }
                if (frame == null) {
                    log("$name: no response within $responseTimeoutMs ms")
                    return null
                }
                when (val s = step(frame)) {
                    is Step.Done -> return s.value
                    Step.Continue -> Unit
                }
            }
        } finally {
            queue.unlock()
        }
    }

    /** Ok → true, Err → false, timeout → null. */
    private suspend fun okOrErr(name: String, command: ByteArray): Boolean? = exchange(name, command) { f ->
        when (f) {
            Frame.Ok -> Step.Done(true)
            is Frame.Err -> {
                log("$name: ERR ${f.code}")
                Step.Done(false)
            }
            Frame.Disabled -> Step.Done(false)
            else -> Step.Continue
        }
    }

    // MARK: connect sequence

    /** Runs the connect sequence; null when the radio did not answer APP_START. */
    suspend fun start(nowEpochSeconds: Long = clock() / 1000): SelfInfo? {
        val self = exchange("APP_START", Commands.appStart()) { f ->
            when (f) {
                is Frame.SelfInfoFrame -> Step.Done(f.info)
                is Frame.Err -> Step.Done(null)
                else -> Step.Continue
            }
        } ?: return null
        _snapshot.update { it.copy(selfInfo = self) }
        log(
            "SELF_INFO received: pubkey=${self.publicKeyHex.take(8)}… nameLen=${self.name.length} freq=${self.radio.freqKhz} kHz " +
                "bw=${self.radio.bwHz} Hz sf=${self.radio.sf} cr=${self.radio.cr} tx=${self.txPowerDbm} dBm"
        )
        val device = exchange("DEVICE_QUERY", Commands.deviceQuery()) { f ->
            when (f) {
                is Frame.DeviceInfoFrame -> Step.Done(f.info)
                is Frame.Err -> Step.Done(null)
                else -> Step.Continue
            }
        }
        if (device != null) {
            _snapshot.update { it.copy(deviceInfo = device) }
            log("DEVICE_INFO received: firmware=${device.firmwareVersion} ver=${device.firmwareVerCode} channels=${device.maxChannels}")
        }
        // ERR = the radio clock is already ahead (the firmware never sets it back): fine
        okOrErr("SET_DEVICE_TIME", Commands.setDeviceTime(nowEpochSeconds))
        refreshBattery()
        refreshContacts()
        refreshChannels()
        drainMessages()
        return self
    }

    suspend fun refreshBattery(): Int? {
        val mv = exchange("GET_BATT_AND_STORAGE", Commands.getBattAndStorage()) { f ->
            when (f) {
                is Frame.BattAndStorage -> Step.Done(f.milliVolts)
                is Frame.Err -> Step.Done(null)
                else -> Step.Continue
            }
        } ?: return null
        _snapshot.update { it.copy(batteryMilliVolts = mv) }
        return mv
    }

    suspend fun refreshContacts(): List<RadioContact>? {
        val collected = mutableListOf<RadioContact>()
        val list = exchange("GET_CONTACTS", Commands.getContacts()) { f ->
            when (f) {
                is Frame.ContactsStart -> Step.Continue
                is Frame.Contact -> {
                    collected += f.contact
                    Step.Continue
                }
                is Frame.EndOfContacts -> Step.Done(collected.toList())
                is Frame.Err -> Step.Done(null)
                else -> Step.Continue
            }
        } ?: return null
        _snapshot.update { it.copy(contacts = list) }
        log("contacts: ${list.size}")
        return list
    }

    /** GET_CHANNEL 0, 1, … until ERR (or the radio's channel count). */
    suspend fun refreshChannels(): List<ChannelSlot> {
        val max = _snapshot.value.deviceInfo?.maxChannels?.takeIf { it > 0 } ?: MAX_CHANNEL_PROBE
        val slots = mutableListOf<ChannelSlot>()
        for (i in 0 until max) {
            val slot = exchange("GET_CHANNEL", Commands.getChannel(i)) { f ->
                when (f) {
                    is Frame.ChannelInfo -> Step.Done(f.slot)
                    is Frame.Err -> Step.Done(null)
                    else -> Step.Continue
                }
            } ?: break
            slots += slot
        }
        _snapshot.update { it.copy(channels = slots) }
        log("channels: ${slots.size} slots, ${slots.count { !it.isEmpty }} set")
        return slots
    }

    /** SYNC_NEXT_MESSAGE until NO_MORE_MESSAGES; a second call while draining makes the running loop go on. */
    suspend fun drainMessages() {
        drainRequested = true
        if (!draining.compareAndSet(false, true)) return
        try {
            while (drainRequested) {
                drainRequested = false
                var guard = 0
                while (guard++ < MAX_DRAIN) {
                    val frame = exchange("SYNC_NEXT_MESSAGE", Commands.syncNextMessage()) { f ->
                        when (f) {
                            is Frame.ContactMessage, is Frame.ChannelMessage -> Step.Done<Frame?>(f)
                            Frame.NoMoreMessages, is Frame.Err -> Step.Done(null)
                            is Frame.OtherResponse -> Step.Done(f) // e.g. channel data: skip it, keep draining
                            else -> Step.Continue
                        }
                    } ?: break
                    if (frame is Frame.ContactMessage) {
                        _snapshot.update { it.copy(heardAtMs = it.heardAtMs + (heardKeyOfPrefix(frame.pubKeyPrefixHex) to clock())) }
                    }
                    if (frame is Frame.ContactMessage || frame is Frame.ChannelMessage) {
                        _events.emit(CoreEvent.MessageReceived(frame, _snapshot.value.lastRssi))
                    }
                }
            }
        } finally {
            draining.set(false)
        }
    }

    private fun heardKeyOfPrefix(prefixHex: String): String =
        _snapshot.value.contacts.firstOrNull { it.publicKeyHex.startsWith(prefixHex) }?.publicKeyHex ?: prefixHex

    // MARK: commands

    suspend fun setRadioParams(params: RadioParams): Boolean {
        val ok = okOrErr("SET_RADIO_PARAMS", Commands.setRadioParams(params)) == true
        if (ok) _snapshot.update { s -> s.copy(selfInfo = s.selfInfo?.copy(radio = params)) }
        return ok
    }

    suspend fun sendDirect(publicKeyOrPrefix: ByteArray, text: String, epochSeconds: Long = clock() / 1000): SendOutcome {
        val outcome = exchange("SEND_TXT_MSG", Commands.sendTxtMsg(epochSeconds, publicKeyOrPrefix, text)) { f ->
            when (f) {
                is Frame.Sent -> Step.Done<SendOutcome>(SendOutcome.Sent(f.expectedAck, f.estTimeoutMs, f.flood))
                is Frame.Err -> Step.Done(SendOutcome.Failed(f.code))
                else -> Step.Continue
            }
        } ?: SendOutcome.Failed(null)
        when (outcome) {
            is SendOutcome.Sent -> log(
                "SENT: to=${Hex.encode(publicKeyOrPrefix.copyOf(4))}… ack=${ackHex(outcome.expectedAck)} " +
                    "timeout=${outcome.estTimeoutMs} ms flood=${outcome.flood} bytes=${Utf8.byteLength(text)}"
            )
            is SendOutcome.Failed -> log("SEND_TXT_MSG failed: err=${outcome.errCode}")
        }
        return outcome
    }

    suspend fun sendChannel(channelIndex: Int, text: String, epochSeconds: Long = clock() / 1000): Boolean {
        val ok = okOrErr("SEND_CHANNEL_TXT_MSG", Commands.sendChannelTxtMsg(channelIndex, epochSeconds, text)) == true
        log("channel message sent: idx=$channelIndex ok=$ok bytes=${Utf8.byteLength(text)}")
        return ok
    }

    suspend fun addContact(publicKey: ByteArray, name: String, nowEpochSeconds: Long = clock() / 1000): Boolean {
        val ok = okOrErr("ADD_UPDATE_CONTACT", Commands.addUpdateContact(publicKey, name, nowEpochSeconds)) == true
        log("contact added: pubkey=${Hex.encode(publicKey.copyOf(4))}… ok=$ok")
        if (ok) {
            val c = RadioContact(publicKey, PsstCoreProtocol.ADV_TYPE_CHAT, 0, -1, Utf8.truncate(name, PsstCoreProtocol.MAX_NAME_BYTES), nowEpochSeconds, nowEpochSeconds)
            _snapshot.update { s -> s.copy(contacts = s.contacts.filterNot { it.publicKey.contentEquals(publicKey) } + c) }
        }
        return ok
    }

    suspend fun setChannel(index: Int, name: String, secret: ByteArray): Boolean {
        val ok = okOrErr("SET_CHANNEL", Commands.setChannel(index, name, secret)) == true
        val slot = ChannelSlot(index, Utf8.truncate(name, PsstCoreProtocol.MAX_NAME_BYTES), secret.copyOf())
        log("channel set: idx=$index kind=${if (slot.isEmpty) "empty" else PsstChannels.kind(slot).name.lowercase()} ok=$ok")
        if (ok) {
            _snapshot.update { s -> s.copy(channels = (s.channels.filterNot { it.index == index } + slot).sortedBy { it.index }) }
        }
        return ok
    }

    suspend fun clearChannel(index: Int): Boolean = setChannel(index, "", ByteArray(PsstCoreProtocol.CHANNEL_SECRET_SIZE))

    // MARK: pushes

    private fun handlePush(frame: Frame) {
        when (frame) {
            Frame.MsgWaiting -> scope.launch { drainMessages() }
            is Frame.SendConfirmed -> {
                log("SEND_CONFIRMED: ack=${ackHex(frame.ack)} rtt=${frame.roundTripMs} ms")
                _events.tryEmit(CoreEvent.SendConfirmed(frame.ack, frame.roundTripMs))
            }
            is Frame.LogRxData -> _snapshot.update { it.copy(lastRssi = frame.rssi, lastSnr = frame.snr) }
            is Frame.NewAdvert -> _snapshot.update { s ->
                s.copy(
                    contacts = s.contacts.filterNot { it.publicKey.contentEquals(frame.contact.publicKey) } + frame.contact,
                    heardAtMs = s.heardAtMs + (frame.contact.publicKeyHex to clock()),
                )
            }
            is Frame.Advert -> _snapshot.update { it.copy(heardAtMs = it.heardAtMs + (Hex.encode(frame.publicKey) to clock())) }
            is Frame.PathUpdated -> _snapshot.update { it.copy(heardAtMs = it.heardAtMs + (Hex.encode(frame.publicKey) to clock())) }
            is Frame.ContactDeleted -> _snapshot.update { s -> s.copy(contacts = s.contacts.filterNot { it.publicKey.contentEquals(frame.publicKey) }) }
            Frame.ContactsFull -> {
                log("contacts full")
                _events.tryEmit(CoreEvent.ContactsFull)
            }
            else -> Unit
        }
    }

    companion object {
        private const val MAX_CHANNEL_PROBE = 64
        private const val MAX_DRAIN = 500

        fun ackHex(ack: Long): String = "%08x".format(ack and 0xFFFFFFFFL)
    }
}

/**
 * Direct messages wait for PUSH_CODE_SEND_CONFIRMED with the expected ack of RESP_CODE_SENT; without it before the
 * deadline they are "not delivered". Deadline = the radio's suggested timeout (clamped 5…120 s) + 2 s.
 */
class DeliveryTracker<K>(private val clock: () -> Long = System::currentTimeMillis) {
    private data class Pending<K>(val key: K, val deadlineMs: Long)

    private val pending = LinkedHashMap<Long, Pending<K>>()

    @Synchronized
    fun expect(ack: Long, key: K, estTimeoutMs: Long): Long {
        val deadline = clock() + deadlineAfter(estTimeoutMs)
        pending[ack] = Pending(key, deadline)
        return deadline
    }

    @Synchronized
    fun confirm(ack: Long): K? = pending.remove(ack)?.key

    /** Keys whose deadline has passed (removed). */
    @Synchronized
    fun expire(): List<K> {
        val now = clock()
        val gone = pending.filterValues { it.deadlineMs <= now }
        gone.keys.forEach { pending.remove(it) }
        return gone.values.map { it.key }
    }

    @Synchronized
    fun isEmpty(): Boolean = pending.isEmpty()

    companion object {
        fun deadlineAfter(estTimeoutMs: Long): Long = estTimeoutMs.coerceIn(5_000L, 120_000L) + 2_000L
    }
}
