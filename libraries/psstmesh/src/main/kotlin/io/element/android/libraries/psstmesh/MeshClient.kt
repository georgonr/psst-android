/*
 * PSST (D99): Meshtastic Client API over any transport (BLE on the phone, serial on the Mac / JVM tool).
 * Protocol (https://meshtastic.org/docs/development/device/client-api/): the client writes ToRadio protobufs; the radio
 * answers with FromRadio protobufs. After connecting the client sends ToRadio.want_config_id = <nonce>; the radio sends
 * my_info, metadata, node_info…, channels, config, module config and finally config_complete_id = <nonce>.
 * Same rules as the iOS MeshClient (delivery states, stop-and-wait frame pacing, 120 s ACK timeout).
 *
 * Threading: every public function and every transport callback runs under one lock; timers run in [scope].
 * The client never changes radio settings (no AdminMessage).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.meshtastic.proto.ChannelProtos
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.Portnums.PortNum
import org.meshtastic.proto.TelemetryProtos
import java.security.SecureRandom
import java.util.UUID

sealed interface TransportState {
    data object Idle : TransportState
    data object Connecting : TransportState
    data object Connected : TransportState
    data class Disconnected(val reason: String?) : TransportState
}

/** Bytes in, bytes out. One [send] = one encoded ToRadio; one [onFromRadio] = one encoded FromRadio. */
interface MeshTransport {
    var onFromRadio: ((ByteArray) -> Unit)?
    var onStateChange: ((TransportState) -> Unit)?
    fun start()
    fun send(toRadio: ByteArray)
    fun stop()
}

sealed interface ClientState {
    data class Disconnected(val reason: String?) : ClientState
    data object Connecting : ClientState
    data object Configuring : ClientState
    data object Ready : ClientState
}

sealed class MeshClientError(message: String) : Exception(message) {
    data object NotReady : MeshClientError("LoRa radio not connected") {
        private fun readResolve(): Any = NotReady
    }

    data class TextTooLong(val maxBytes: Int) : MeshClientError("message too long (max $maxBytes bytes)")
    data object UnknownPeer : MeshClientError("node not linked with a psst contact") {
        private fun readResolve(): Any = UnknownPeer
    }

    data object Empty : MeshClientError("empty message") {
        private fun readResolve(): Any = Empty
    }
}

/** Things worth telling the user (the UI turns them into texts); [MeshClient.lastLog] has the English log lines. */
sealed interface MeshEvent {
    data class ConfigLoaded(val nodes: Int, val channels: Int) : MeshEvent
    data class RadioRejected(val packetId: Long, val code: Int) : MeshEvent
    data class RadioNotification(val message: String) : MeshEvent
    data object RadioRebooted : MeshEvent
    data class EncryptedPart(val received: Int, val of: Int, val peerName: String) : MeshEvent
    data class FrameFromUnlinkedNode(val node: Long) : MeshEvent
    data class ReplayRejected(val counter: Long, val peerName: String) : MeshEvent
    data class VerificationFailed(val peerName: String) : MeshEvent
}

/**
 * Port numbers used here (portnums.proto): TEXT_MESSAGE_APP = 1, ROUTING_APP = 5, NODEINFO_APP = 4,
 * TELEMETRY_APP = 67, PRIVATE_APP = 256 (psst frames — other Meshtastic apps do not show them as text).
 */
class MeshClient(
    val transport: MeshTransport,
    private val store: LabStateStore?,
    private val identityProvider: () -> LabIdentity,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: java.util.Random = SecureRandom(),
) {
    private val lock = Any()

    var state: ClientState = ClientState.Disconnected(null)
        private set
    var myNodeNum: Long? = null
        private set
    var firmwareVersion: String? = null
        private set

    /** LoRa region (Meshtastic RegionCode name, e.g. EU_868), null until the config arrived. */
    var region: String? = null
        private set
    var modemPreset: String? = null
        private set
    var channels: Map<Int, ChannelInfo> = emptyMap()
        private set
    private val log = ArrayDeque<String>()
    val lastLog: List<String> get() = synchronized(lock) { log.toList() }
    var lastEvent: MeshEvent? = null
        private set

    var labState: LabState
        private set
    private val identity: LabIdentity? by lazy { runCatching(identityProvider).getOrNull() }
    private val inbox: LabInbox
    private var configNonce: Long = 0
    private var heartbeatJob: Job? = null
    private var timeoutJob: Job? = null

    private val _revision = MutableStateFlow(0L)

    /** Bumps on every change of state, nodes, messages, peers. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    var onChange: (() -> Unit)? = null
    var onEvent: ((MeshEvent) -> Unit)? = null
    var onIncomingMessage: ((LoRaMessage) -> Unit)? = null

    /** Gap between two frames of a chunked message after the ACK of the previous one. */
    var frameGapMs: Long = 1_000

    init {
        val s = store?.load() ?: LabState()
        labState = s
        inbox = LabInbox(s.replayWindows)
        myNodeNum = s.myNodeNum
        transport.onFromRadio = { d -> handleFromRadio(d) }
        transport.onStateChange = { st -> transportChanged(st) }
    }

    val myIdentity: LabIdentity? get() = identity

    // MARK: Connection

    fun connect() {
        synchronized(lock) {
            state = ClientState.Connecting
            changed()
        }
        transport.start()
    }

    fun disconnect() {
        synchronized(lock) {
            heartbeatJob?.cancel()
            heartbeatJob = null
        }
        transport.stop()
        synchronized(lock) {
            state = ClientState.Disconnected(null)
            changed()
        }
    }

    /** Stops the timers (the client is not used any more). */
    fun close() {
        synchronized(lock) {
            heartbeatJob?.cancel()
            timeoutJob?.cancel()
            heartbeatJob = null
            timeoutJob = null
        }
    }

    private fun transportChanged(st: TransportState) = synchronized(lock) {
        when (st) {
            TransportState.Connected -> {
                state = ClientState.Configuring
                requestConfig()
                heartbeatJob?.cancel()
                // the serial API drops idle clients after a while; official clients send a heartbeat every few minutes
                heartbeatJob = scope.launch {
                    while (isActive) {
                        delay(HEARTBEAT_MS)
                        sendHeartbeat()
                    }
                }
                if (timeoutJob == null) {
                    timeoutJob = scope.launch {
                        while (isActive) {
                            delay(TIMEOUT_CHECK_MS)
                            expireUnacked()
                        }
                    }
                }
            }
            TransportState.Connecting -> state = ClientState.Connecting
            TransportState.Idle -> state = ClientState.Disconnected(null)
            is TransportState.Disconnected -> {
                heartbeatJob?.cancel()
                heartbeatJob = null
                state = ClientState.Disconnected(st.reason)
                frameQueue.clear()
                inFlight = null
                failPending(FailReason.ConnectionLost)
            }
        }
        changed()
    }

    fun requestConfig() = synchronized(lock) {
        configNonce = 1L + (random.nextInt(Int.MAX_VALUE - 1)).toLong()
        send(MeshProtos.ToRadio.newBuilder().setWantConfigId(configNonce.toInt()).build())
    }

    private fun sendHeartbeat() = synchronized(lock) {
        send(MeshProtos.ToRadio.newBuilder().setHeartbeat(MeshProtos.Heartbeat.getDefaultInstance()).build())
    }

    private fun send(tr: MeshProtos.ToRadio) {
        transport.send(tr.toByteArray())
    }

    // MARK: Incoming

    fun handleFromRadio(data: ByteArray) = synchronized(lock) {
        if (data.isEmpty()) return@synchronized
        val fr = try {
            MeshProtos.FromRadio.parseFrom(data)
        } catch (e: InvalidProtocolBufferException) {
            return@synchronized
        }
        when (fr.payloadVariantCase) {
            MeshProtos.FromRadio.PayloadVariantCase.MY_INFO -> {
                val num = fr.myInfo.myNodeNum.u32()
                myNodeNum = num
                mutate { it.copy(myNodeNum = num) }
            }
            MeshProtos.FromRadio.PayloadVariantCase.NODE_INFO -> upsert(fr.nodeInfo)
            MeshProtos.FromRadio.PayloadVariantCase.METADATA -> firmwareVersion = fr.metadata.firmwareVersion
            MeshProtos.FromRadio.PayloadVariantCase.CHANNEL -> {
                val ch = fr.channel
                channels = if (ch.role == ChannelProtos.Channel.Role.DISABLED) {
                    channels - ch.index
                } else {
                    channels + (ch.index to ChannelInfo(ch.index, ch.settings.name, ch.role.name, ch.settings.psk.size()))
                }
            }
            MeshProtos.FromRadio.PayloadVariantCase.CONFIG -> {
                if (fr.config.hasLora()) {
                    region = fr.config.lora.region.name
                    modemPreset = fr.config.lora.modemPreset.name
                }
            }
            MeshProtos.FromRadio.PayloadVariantCase.CONFIG_COMPLETE_ID -> {
                if (fr.configCompleteId.u32() == configNonce) {
                    state = ClientState.Ready
                    event(MeshEvent.ConfigLoaded(labState.nodes.size, channels.size), "config loaded: ${labState.nodes.size} nodes, ${channels.size} channels")
                    pumpFrames()
                }
            }
            MeshProtos.FromRadio.PayloadVariantCase.PACKET -> handlePacket(fr.packet)
            MeshProtos.FromRadio.PayloadVariantCase.QUEUESTATUS -> {
                val q = fr.queueStatus
                if (q.res != 0) event(MeshEvent.RadioRejected(q.meshPacketId.u32(), q.res), "radio rejected packet ${q.meshPacketId.u32()}: error ${q.res}")
            }
            MeshProtos.FromRadio.PayloadVariantCase.CLIENTNOTIFICATION -> {
                val m = fr.clientNotification.message
                event(MeshEvent.RadioNotification(m), "radio: $m")
            }
            MeshProtos.FromRadio.PayloadVariantCase.LOG_RECORD -> log(fr.logRecord.message)
            MeshProtos.FromRadio.PayloadVariantCase.REBOOTED -> {
                event(MeshEvent.RadioRebooted, "radio rebooted")
                requestConfig()
            }
            else -> Unit
        }
        changed()
    }

    private fun upsert(ni: MeshProtos.NodeInfo) {
        val num = ni.num.u32()
        var n = labState.nodes[num] ?: MeshNode(num)
        if (ni.hasUser()) {
            val u = ni.user
            n = n.copy(
                userId = u.id.ifEmpty { MeshNode.userId(num) },
                longName = u.longName,
                shortName = u.shortName,
                hwModel = u.hwModel.nameOrNumber(),
                hasPkiKey = n.hasPkiKey || !u.publicKey.isEmpty,
            )
        }
        if (ni.lastHeard != 0) n = n.copy(lastHeard = ni.lastHeard.u32() * 1000)
        if (ni.snr != 0f) n = n.copy(snr = ni.snr)
        if (ni.hasHopsAway()) n = n.copy(hopsAway = ni.hopsAway)
        if (ni.hasDeviceMetrics()) {
            val dm = ni.deviceMetrics
            if (dm.hasBatteryLevel()) n = n.copy(batteryLevel = dm.batteryLevel)
            if (dm.hasVoltage()) n = n.copy(voltage = dm.voltage)
        }
        n = n.copy(viaMqtt = ni.viaMqtt)
        val node = n
        mutate { it.copy(nodes = it.nodes + (num to node)) }
    }

    private fun touch(num: Long, p: MeshProtos.MeshPacket) {
        if (num == myNodeNum) return
        var n = labState.nodes[num] ?: MeshNode(num)
        n = n.copy(lastHeard = if (p.rxTime != 0) p.rxTime.u32() * 1000 else clock())
        if (p.rxSnr != 0f) n = n.copy(snr = p.rxSnr)
        if (p.rxRssi != 0) n = n.copy(rssi = p.rxRssi)
        if (p.hopStart > 0 && p.hopStart >= p.hopLimit) n = n.copy(hopsAway = p.hopStart - p.hopLimit)
        n = n.copy(viaMqtt = p.viaMqtt)
        val node = n
        mutate { it.copy(nodes = it.nodes + (num to node)) }
    }

    private fun handlePacket(p: MeshProtos.MeshPacket) {
        val from = p.from.u32()
        touch(from, p)
        if (p.payloadVariantCase != MeshProtos.MeshPacket.PayloadVariantCase.DECODED) return // still encrypted: not for us
        val d = p.decoded
        when (d.portnum) {
            PortNum.TEXT_MESSAGE_APP -> {
                val toMe = p.to.u32() != BROADCAST
                val channelSecurity = channels[p.channel]?.security ?: MessageSecurity.MeshtasticChannel
                val security = if (toMe && p.pkiEncrypted) MessageSecurity.MeshtasticPki else channelSecurity
                val m = LoRaMessage(
                    id = UUID.randomUUID().toString(),
                    conversation = if (toMe) Conversation.Direct(from) else Conversation.Channel(p.channel),
                    outgoing = false,
                    fromNode = from,
                    text = d.payload.toStringUtf8(),
                    date = if (p.rxTime != 0) p.rxTime.u32() * 1000 else clock(),
                    security = security,
                    state = DeliveryState.Delivered,
                    packetIds = listOf(p.id.u32()),
                    rxSnr = p.rxSnr,
                    rxRssi = p.rxRssi,
                    hops = if (p.hopStart > 0) p.hopStart - p.hopLimit else null,
                )
                appendIncoming(m)
            }
            PortNum.PRIVATE_APP -> handleLabFrame(d.payload.toByteArray(), p)
            PortNum.ROUTING_APP -> {
                val r = try {
                    MeshProtos.Routing.parseFrom(d.payload)
                } catch (e: InvalidProtocolBufferException) {
                    return
                }
                handleRouting(r, d.requestId.u32(), from)
            }
            PortNum.NODEINFO_APP -> {
                val u = try {
                    MeshProtos.User.parseFrom(d.payload)
                } catch (e: InvalidProtocolBufferException) {
                    return
                }
                upsert(MeshProtos.NodeInfo.newBuilder().setNum(p.from).setUser(u).build())
            }
            PortNum.TELEMETRY_APP -> {
                val t = try {
                    TelemetryProtos.Telemetry.parseFrom(d.payload)
                } catch (e: InvalidProtocolBufferException) {
                    return
                }
                if (t.variantCase == TelemetryProtos.Telemetry.VariantCase.DEVICE_METRICS) {
                    val dm = t.deviceMetrics
                    var n = labState.nodes[from] ?: MeshNode(from)
                    if (dm.hasBatteryLevel()) n = n.copy(batteryLevel = dm.batteryLevel)
                    if (dm.hasVoltage()) n = n.copy(voltage = dm.voltage)
                    val node = n
                    mutate { it.copy(nodes = it.nodes + (from to node)) }
                }
            }
            else -> Unit
        }
    }

    private fun appendIncoming(m: LoRaMessage) {
        // the radio may hand a packet to the client twice (e.g. after a reconnect): de-duplicate by packet ID + sender
        if (labState.messages.any { !it.outgoing && it.fromNode == m.fromNode && it.packetIds == m.packetIds }) return
        mutate { it.copy(messages = it.messages + m) }
        onIncomingMessage?.invoke(m)
    }

    private fun handleLabFrame(payload: ByteArray, p: MeshProtos.MeshPacket) {
        if (!LabFrame.isLabFrame(payload)) return
        val from = p.from.u32()
        val peer = labState.peers[from]?.card
        if (peer == null) {
            event(MeshEvent.FrameFromUnlinkedNode(from), "psst encrypted frame from unlinked node ${MeshNode.userId(from)} — dropped")
            return
        }
        val id = identity ?: return
        val me = myNodeNum ?: return
        if (p.to.u32() != me) return
        val peerName = peer.name.ifEmpty { MeshNode.userId(from) }
        try {
            when (val r = inbox.receive(payload, peer, id, me, clock())) {
                is LabInbox.Result.Incomplete ->
                    event(MeshEvent.EncryptedPart(r.received, r.of, peerName), "part ${r.received}/${r.of} of an encrypted message from $peerName")
                LabInbox.Result.DuplicateFrame -> Unit
                is LabInbox.Result.Message -> {
                    val m = LoRaMessage(
                        id = UUID.randomUUID().toString(),
                        conversation = Conversation.Direct(from),
                        outgoing = false,
                        fromNode = from,
                        text = r.text,
                        date = clock(),
                        security = MessageSecurity.PsstE2E,
                        state = DeliveryState.Delivered,
                        packetIds = listOf(p.id.u32()),
                        chunks = r.chunks,
                        rxSnr = p.rxSnr,
                        rxRssi = p.rxRssi,
                    )
                    mutate { it.copy(replayWindows = inbox.windows) }
                    appendIncoming(m)
                }
            }
        } catch (e: LabCryptoError.Replayed) {
            event(MeshEvent.ReplayRejected(e.counter, peerName), "replayed encrypted message (counter ${e.counter}) from $peerName — rejected")
        } catch (e: Exception) {
            event(MeshEvent.VerificationFailed(peerName), "encrypted message from $peerName could not be verified: ${e.message}")
        }
    }

    private fun handleRouting(r: MeshProtos.Routing, requestId: Long, from: Long) {
        if (requestId == 0L) return
        val i = labState.messages.indexOfLast { it.outgoing && requestId in it.packetIds }
        if (i < 0) return
        var m = labState.messages[i]
        val error = if (r.variantCase == MeshProtos.Routing.VariantCase.ERROR_REASON) r.errorReason else null
        if (error != null && error != MeshProtos.Routing.Error.NONE) {
            if (m.state != DeliveryState.Delivered) m = m.copy(state = DeliveryState.Failed(FailReason.Routing(error.nameOrNumber())))
        } else {
            val destination = (m.conversation as? Conversation.Direct)?.node
            if (destination != null && from == destination) {
                val acked = if (requestId in m.ackedPacketIds) m.ackedPacketIds else m.ackedPacketIds + requestId
                m = m.copy(
                    ackedPacketIds = acked,
                    state = if (acked.toSet() == m.packetIds.toSet()) DeliveryState.Delivered else DeliveryState.Sent,
                )
            } else {
                // implicit ACK (our radio heard a neighbour relay it) or the broadcast was transmitted
                val relayed = if (requestId in m.relayedPacketIds) m.relayedPacketIds else m.relayedPacketIds + requestId
                m = m.copy(relayedPacketIds = relayed, state = if (m.state != DeliveryState.Delivered) DeliveryState.Sent else m.state)
            }
        }
        val updated = m.copy(lastActivity = clock())
        mutate { s -> s.copy(messages = s.messages.toMutableList().also { it[i] = updated }) }
        if (inFlight?.packetId == requestId) {
            inFlight = null
            if (updated.state is DeliveryState.Failed) frameQueue.removeAll { it.messageId == updated.id }
            // let the channel clear (the ACK just came over the air) before the next frame
            if (frameGapMs <= 0) {
                pumpFrames()
            } else {
                scope.launch {
                    delay(frameGapMs)
                    synchronized(lock) {
                        pumpFrames()
                        changed()
                    }
                }
            }
        }
    }

    // MARK: Frame pacing (stop-and-wait)
    // All frames of a chunked message handed to the radio at once compete with the ACKs for airtime; on the real
    // Heltec ↔ T-LoRa test only 1 of 3 frames was ACKed within 120 s. One frame in flight at a time: the next frame
    // goes out after the radio reports the ACK / error of the previous one (or after FRAME_TIMEOUT_MS).
    private data class PendingFrame(val messageId: String, val packetId: Long, val to: Long, val payload: ByteArray)
    private data class InFlight(val packetId: Long, val since: Long)

    private val frameQueue = ArrayDeque<PendingFrame>()
    private var inFlight: InFlight? = null

    private fun pumpFrames() {
        if (inFlight != null || state != ClientState.Ready || frameQueue.isEmpty()) return
        val f = frameQueue.removeFirst()
        inFlight = InFlight(f.packetId, clock())
        sendPacket(f.packetId, f.to, 0, PortNum.PRIVATE_APP, f.payload)
    }

    val framesWaiting: Int get() = synchronized(lock) { frameQueue.size + if (inFlight == null) 0 else 1 }

    /** Runs the periodic checks now (normally every 10 s). */
    fun expireUnacked() = synchronized(lock) {
        val now = clock()
        var changedAny = false
        inFlight?.let { f ->
            if (now - f.since > FRAME_TIMEOUT_MS) {
                inFlight = null // the radio's own retries are over by now; the message timeout below decides
                pumpFrames()
                changedAny = true
            }
        }
        val waiting = frameQueue.map { it.messageId }.toSet()
        val messages = labState.messages.toMutableList()
        for (i in messages.indices) {
            val m = messages[i]
            if (!m.outgoing || m.id in waiting) continue
            if ((m.state == DeliveryState.Queued || m.state == DeliveryState.Sent) && now - (m.lastActivity ?: m.date) > ACK_TIMEOUT_MS) {
                if (m.conversation is Conversation.Direct) {
                    messages[i] = m.copy(state = DeliveryState.Failed(FailReason.AckTimeout((ACK_TIMEOUT_MS / 1000).toInt())))
                    changedAny = true
                } else if (m.state == DeliveryState.Queued) {
                    messages[i] = m.copy(state = DeliveryState.Failed(FailReason.NotSent))
                    changedAny = true
                }
            }
        }
        if (changedAny) {
            mutate { it.copy(messages = messages) }
            changed()
        }
    }

    private fun failPending(reason: FailReason) {
        if (labState.messages.none { it.outgoing && it.state == DeliveryState.Queued }) return
        mutate { s ->
            s.copy(messages = s.messages.map { if (it.outgoing && it.state == DeliveryState.Queued) it.copy(state = DeliveryState.Failed(reason)) else it })
        }
    }

    // MARK: Sending

    /** Plain Meshtastic text (TEXT_MESSAGE_APP): to the channel (broadcast) or directly to a node. */
    fun sendText(text: String, conversation: Conversation): LoRaMessage = synchronized(lock) {
        val me = myNodeNum
        if (state != ClientState.Ready || me == null) throw MeshClientError.NotReady
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) throw MeshClientError.Empty
        if (bytes.size > MAX_PLAIN_TEXT_BYTES) throw MeshClientError.TextTooLong(MAX_PLAIN_TEXT_BYTES)
        val (dest, channel) = when (conversation) {
            is Conversation.Channel -> BROADCAST to conversation.index
            is Conversation.Direct -> conversation.node to 0
        }
        val id = newPacketId()
        sendPacket(id, dest, channel, PortNum.TEXT_MESSAGE_APP, bytes)
        val security = if (conversation is Conversation.Direct && labState.nodes[conversation.node]?.hasPkiKey == true) {
            MessageSecurity.MeshtasticPki
        } else {
            channels[channel]?.security ?: MessageSecurity.MeshtasticChannel
        }
        val m = LoRaMessage(
            id = UUID.randomUUID().toString(),
            conversation = conversation,
            outgoing = true,
            fromNode = me,
            text = text,
            date = clock(),
            security = security,
            state = DeliveryState.Queued,
            packetIds = listOf(id),
        )
        mutate { it.copy(messages = it.messages + m) }
        changed()
        m
    }

    /** psst E2E message to a linked peer (PRIVATE_APP, one packet per frame, each with want_ack). */
    fun sendEncrypted(text: String, node: Long): LoRaMessage = synchronized(lock) {
        val me = myNodeNum
        val id = identity
        if (state != ClientState.Ready || me == null || id == null) throw MeshClientError.NotReady
        val peer = labState.peers[node] ?: throw MeshClientError.UnknownPeer
        if (text.isEmpty()) throw MeshClientError.Empty
        if (text.toByteArray(Charsets.UTF_8).size > LabFormat.maxTextBytes()) throw MeshClientError.TextTooLong(LabFormat.maxTextBytes())
        val counted = peer.copy(sendCounter = peer.sendCounter + 1)
        // persisted before anything goes on air: a counter is never reused
        mutate { it.copy(peers = it.peers + (node to counted)) }
        val frames = LabCrypto.seal(text, counted.sendCounter, id, me, counted.card)
        val ids = frames.map { newPacketId() }
        val m = LoRaMessage(
            id = UUID.randomUUID().toString(),
            conversation = Conversation.Direct(node),
            outgoing = true,
            fromNode = me,
            text = text,
            date = clock(),
            security = MessageSecurity.PsstE2E,
            state = DeliveryState.Queued,
            packetIds = ids,
            chunks = frames.size,
        )
        mutate { it.copy(messages = it.messages + m) }
        ids.zip(frames).forEach { (pid, f) -> frameQueue.addLast(PendingFrame(m.id, pid, node, f)) }
        pumpFrames()
        changed()
        m
    }

    private fun sendPacket(id: Long, to: Long, channel: Int, port: PortNum, payload: ByteArray) {
        val data = MeshProtos.Data.newBuilder().setPortnum(port).setPayload(ByteString.copyFrom(payload))
        val p = MeshProtos.MeshPacket.newBuilder()
            .setId(id.toInt())
            .setTo(to.toInt())
            .setChannel(channel)
            .setWantAck(true)
            .setDecoded(data)
        send(MeshProtos.ToRadio.newBuilder().setPacket(p).build())
    }

    private fun newPacketId(): Long = 1L + random.nextInt(0x7FFF_FFFF - 1)

    // MARK: Peers

    fun link(card: PeerCard, source: String, linkedAt: Long = clock()) = synchronized(lock) {
        val existing = labState.peers[card.nodeNum]
        val peer = when {
            existing == null -> LabPeer(card, source, linkedAt, 0)
            !existing.card.publicKey.contentEquals(card.publicKey) -> {
                // a new key for the node: new key pair on the other side → old counters/windows no longer apply
                inbox.resetWindow(card.nodeNum)
                mutate { it.copy(replayWindows = it.replayWindows - card.nodeNum) }
                LabPeer(card, source, linkedAt, 0)
            }
            else -> existing.copy(card = card, source = source, linkedAt = linkedAt)
        }
        mutate { s ->
            var peers = s.peers
            // a Matrix user moving to another node: drop the old binding
            card.matrixUserId?.let { mx -> peers = peers.filterNot { (n, p) -> p.card.matrixUserId == mx && n != card.nodeNum } }
            s.copy(peers = peers + (card.nodeNum to peer))
        }
        changed()
    }

    fun unlink(node: Long) = synchronized(lock) {
        mutate { it.copy(peers = it.peers - node) }
        changed()
    }

    /** Test tooling only: makes the next counter towards [node] at least [atLeast] + 1. */
    fun reserveCounters(node: Long, atLeast: Long) = synchronized(lock) {
        val p = labState.peers[node] ?: return@synchronized
        if (p.sendCounter < atLeast) mutate { it.copy(peers = it.peers + (node to p.copy(sendCounter = atLeast))) }
    }

    fun myCard(matrixUserId: String?, name: String): PeerCard? = synchronized(lock) {
        val me = myNodeNum ?: return@synchronized null
        val id = identity ?: return@synchronized null
        PeerCard(me, id.publicKey, matrixUserId, name)
    }

    fun peer(node: Long): LabPeer? = synchronized(lock) { labState.peers[node] }

    fun peer(matrixUserId: String): LabPeer? = synchronized(lock) { labState.peers.values.firstOrNull { it.card.matrixUserId == matrixUserId } }

    /**
     * A text message of a psst chat. A card is accepted only from its own Matrix user (the sender of the end-to-end
     * encrypted message must be the user named in the card). Cards are applied in time order: a card older than the
     * binding we have (e.g. met again while scrolling back in the history) never replaces a newer one.
     * @return the new peer, or null when nothing changed
     */
    fun receivedMatrixMessage(body: String, sender: String, isOwn: Boolean, timestampMs: Long): LabPeer? = synchronized(lock) {
        if (isOwn || !body.contains(PeerCard.PREFIX)) return@synchronized null
        val card = PeerCard.find(body) ?: return@synchronized null
        if (card.matrixUserId != sender) return@synchronized null
        labState.peers[card.nodeNum]?.let { if (it.card == card) return@synchronized null }
        peer(sender)?.let { if (it.linkedAt >= timestampMs) return@synchronized null }
        link(card, LabPeer.SOURCE_MATRIX, timestampMs)
        labState.peers[card.nodeNum]
    }

    /** Scanned / pasted card. */
    fun linkScanned(text: String): PeerCard? = synchronized(lock) {
        val card = PeerCard.find(text) ?: return@synchronized null
        link(card, LabPeer.SOURCE_QR)
        card
    }

    fun markCardSent(matrixUserId: String) = synchronized(lock) {
        mutate { it.copy(cardsSentTo = it.cardsSentTo + (matrixUserId to clock())) }
        changed()
    }

    fun rememberDevice(id: String?, name: String?) = synchronized(lock) {
        mutate { it.copy(lastDeviceId = id, lastDeviceName = name) }
        changed()
    }

    fun deleteMessages(conversation: Conversation) = synchronized(lock) {
        mutate { s -> s.copy(messages = s.messages.filterNot { it.conversation == conversation }) }
        changed()
    }

    // MARK: Helpers

    fun node(num: Long): MeshNode? = synchronized(lock) { labState.nodes[num] }

    val myNode: MeshNode? get() = synchronized(lock) { myNodeNum?.let { labState.nodes[it] } }

    fun messages(c: Conversation): List<LoRaMessage> = synchronized(lock) { labState.messages.filter { it.conversation == c } }

    fun message(id: String): LoRaMessage? = synchronized(lock) { labState.messages.firstOrNull { it.id == id } }

    private fun event(e: MeshEvent, text: String) {
        lastEvent = e
        log(text)
        onEvent?.invoke(e)
    }

    private fun log(s: String) {
        log.addLast(s)
        while (log.size > 200) log.removeFirst()
    }

    private fun changed() {
        _revision.value = _revision.value + 1
        onChange?.invoke()
    }

    private inline fun mutate(block: (LabState) -> LabState) {
        labState = block(labState)
        store?.save(labState)
    }

    companion object {
        const val MAX_PLAIN_TEXT_BYTES = 200
        const val BROADCAST = 0xFFFF_FFFFL
        const val ACK_TIMEOUT_MS = 120_000L
        const val FRAME_TIMEOUT_MS = 75_000L
        const val HEARTBEAT_MS = 60_000L
        const val TIMEOUT_CHECK_MS = 10_000L

        /** Bytes [text] needs as a plain Meshtastic text. */
        fun utf8Size(text: String) = text.toByteArray(Charsets.UTF_8).size
    }
}

/** fixed32 / uint32 field → 0..0xFFFFFFFF */
internal fun Int.u32(): Long = toLong() and 0xFFFF_FFFFL

private fun <E> E.nameOrNumber(): String where E : Enum<E>, E : com.google.protobuf.Internal.EnumLite =
    if (name == "UNRECOGNIZED") "UNKNOWN" else name
