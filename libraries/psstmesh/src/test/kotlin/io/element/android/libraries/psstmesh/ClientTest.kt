/*
 * PSST (D99): MeshClient (Client API state machine, delivery states, stop-and-wait pacing, timeouts, E2E send/receive)
 * with a fake transport and a simulated two-phone mesh — same cases as the iOS ClientTests, plus the timeouts on a
 * virtual clock.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import com.google.common.truth.Truth.assertThat
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.meshtastic.proto.ChannelProtos
import org.meshtastic.proto.ConfigProtos
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.Portnums.PortNum

class FakeTransport : MeshTransport {
    override var onFromRadio: ((ByteArray) -> Unit)? = null
    override var onStateChange: ((TransportState) -> Unit)? = null
    val sent = mutableListOf<MeshProtos.ToRadio>()
    var onSend: ((MeshProtos.ToRadio) -> Unit)? = null
    var starts = 0
    override fun start() {
        starts++
        onStateChange?.invoke(TransportState.Connected)
    }

    override fun send(toRadio: ByteArray) {
        val t = MeshProtos.ToRadio.parseFrom(toRadio)
        sent += t
        onSend?.invoke(t)
    }

    override fun stop() {
        onStateChange?.invoke(TransportState.Disconnected(null))
    }

    fun inject(fr: MeshProtos.FromRadio) = onFromRadio?.invoke(fr.toByteArray())
    val packets get() = sent.filter { it.hasPacket() }.map { it.packet }
}

fun fromRadio(block: MeshProtos.FromRadio.Builder.() -> Unit): MeshProtos.FromRadio = MeshProtos.FromRadio.newBuilder().apply(block).build()

fun routing(requestId: Int, from: Long, to: Long, error: MeshProtos.Routing.Error = MeshProtos.Routing.Error.NONE): MeshProtos.FromRadio {
    val r = MeshProtos.Routing.newBuilder().setErrorReason(error).build()
    val d = MeshProtos.Data.newBuilder().setPortnum(PortNum.ROUTING_APP).setPayload(r.toByteString()).setRequestId(requestId)
    val p = MeshProtos.MeshPacket.newBuilder().setFrom(from.toInt()).setTo(to.toInt()).setDecoded(d).setId((1..999_999).random())
    return fromRadio { setPacket(p) }
}

fun readyClient(
    scope: CoroutineScope,
    clock: () -> Long,
    node: Long,
    others: List<Long> = emptyList(),
    store: LabStateStore? = null,
    identity: LabIdentity = LabIdentity.generate(),
): kotlin.Pair<MeshClient, FakeTransport> {
    val t = FakeTransport()
    val c = MeshClient(t, store, { identity }, scope, clock)
    c.frameGapMs = 0
    c.connect()
    val nonce = t.sent.last().wantConfigId
    t.inject(fromRadio { setMyInfo(MeshProtos.MyNodeInfo.newBuilder().setMyNodeNum(node.toInt())) })
    for (n in listOf(node) + others) {
        val user = MeshProtos.User.newBuilder().setLongName("Node $n").setShortName("N")
        if (n != node) user.setPublicKey(ByteString.copyFrom(ByteArray(32) { 7 }))
        t.inject(fromRadio { setNodeInfo(MeshProtos.NodeInfo.newBuilder().setNum(n.toInt()).setUser(user).setSnr(6.5f)) })
    }
    val ch = ChannelProtos.Channel.newBuilder().setIndex(0).setRole(ChannelProtos.Channel.Role.PRIMARY)
        .setSettings(ChannelProtos.ChannelSettings.newBuilder().setPsk(ByteString.copyFrom(byteArrayOf(1))))
    t.inject(fromRadio { setChannel(ch) })
    val lora = ConfigProtos.Config.LoRaConfig.newBuilder().setRegion(ConfigProtos.Config.LoRaConfig.RegionCode.EU_868)
    t.inject(fromRadio { setConfig(ConfigProtos.Config.newBuilder().setLora(lora)) })
    t.inject(fromRadio { setConfigCompleteId(nonce) })
    return c to t
}

class ClientTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val me = 0xBD46_0DF0L
    private val other = 0xEA25_1718L

    private fun TestScope.ready(node: Long = me, others: List<Long> = listOf(
        other
    ), store: LabStateStore? = null, identity: LabIdentity = LabIdentity.generate()) =
        readyClient(backgroundScope, { testScheduler.currentTime }, node, others, store, identity)

    @Test
    fun `connect sequence`() = runTest {
        val (c, t) = ready()
        assertThat(t.sent.first().wantConfigId).isNotEqualTo(0)
        assertThat(c.state).isEqualTo(ClientState.Ready)
        assertThat(c.myNodeNum).isEqualTo(me)
        assertThat(c.labState.nodes).hasSize(2)
        assertThat(c.channels[0]?.security).isEqualTo(MessageSecurity.MeshtasticDefaultKey)
        assertThat(c.region).isEqualTo("EU_868")
        assertThat(c.node(other)?.hasPkiKey).isTrue()
        assertThat(c.lastEvent).isEqualTo(MeshEvent.ConfigLoaded(2, 1))
    }

    @Test
    fun `wrong config nonce does not finish`() = runTest {
        val t = FakeTransport()
        val c = MeshClient(t, null, { LabIdentity.generate() }, backgroundScope, { testScheduler.currentTime })
        c.connect()
        t.inject(fromRadio { setConfigCompleteId(t.sent.last().wantConfigId + 1) })
        assertThat(c.state).isEqualTo(ClientState.Configuring)
    }

    @Test
    fun `heartbeat every 60 s while connected`() = runTest {
        val (c, t) = ready()
        advanceTimeBy(MeshClient.HEARTBEAT_MS * 3 + 1)
        assertThat(t.sent.count { it.hasHeartbeat() }).isEqualTo(3)
        c.disconnect()
        advanceTimeBy(MeshClient.HEARTBEAT_MS * 3)
        assertThat(t.sent.count { it.hasHeartbeat() }).isEqualTo(3)
    }

    @Test
    fun `rebooted radio is asked for its config again`() = runTest {
        val (_, t) = ready()
        val before = t.sent.count { it.wantConfigId != 0 }
        t.inject(fromRadio { setRebooted(true) })
        assertThat(t.sent.count { it.wantConfigId != 0 }).isEqualTo(before + 1)
    }

    @Test
    fun `direct text delivery states`() = runTest {
        val (c, t) = ready()
        val m = c.sendText("ahoj", Conversation.Direct(other))
        val p = t.packets.last()
        assertThat(p.to.u32()).isEqualTo(other)
        assertThat(p.wantAck).isTrue()
        assertThat(p.decoded.portnum).isEqualTo(PortNum.TEXT_MESSAGE_APP)
        assertThat(p.decoded.payload.toStringUtf8()).isEqualTo("ahoj")
        assertThat(m.security).isEqualTo(MessageSecurity.MeshtasticPki)
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Queued)
        t.inject(routing(p.id, from = me, to = me)) // implicit ACK (relayed)
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Sent)
        t.inject(routing(p.id, from = other, to = me))
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Delivered)
    }

    @Test
    fun `broadcast and failure`() = runTest {
        val (c, t) = ready()
        c.sendText("všetkým", Conversation.Channel(0))
        val p = t.packets.last()
        assertThat(p.to.u32()).isEqualTo(0xFFFF_FFFFL)
        assertThat(p.channel).isEqualTo(0)
        assertThat(c.labState.messages.last().security).isEqualTo(MessageSecurity.MeshtasticDefaultKey)
        t.inject(routing(p.id, from = me, to = me))
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Sent)
        c.sendText("x", Conversation.Direct(other))
        t.inject(routing(t.packets.last().id, from = me, to = me, error = MeshProtos.Routing.Error.MAX_RETRANSMIT))
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Failed(FailReason.Routing("MAX_RETRANSMIT")))
        // a later relay report moves it back to "sent" (same rule as on iOS), never to "delivered"
        t.inject(routing(t.packets.last().id, from = me, to = me))
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Sent)
    }

    @Test
    fun `limits`() = runTest {
        val (c, _) = ready()
        assertThat(assertThrows(MeshClientError.TextTooLong::class.java) { c.sendText("č".repeat(101), Conversation.Channel(0)) }.maxBytes)
            .isEqualTo(200)
        c.sendText("č".repeat(100), Conversation.Channel(0)) // exactly 200 bytes
        assertThrows(MeshClientError.Empty::class.java) { c.sendText("", Conversation.Channel(0)) }
        assertThrows(MeshClientError.UnknownPeer::class.java) { c.sendEncrypted("x", other) }
        val off = MeshClient(FakeTransport(), null, { LabIdentity.generate() }, backgroundScope)
        assertThrows(MeshClientError.NotReady::class.java) { off.sendText("x", Conversation.Channel(0)) }
        c.link(PeerCard(other, LabIdentity.generate().publicKey, null, "B"), LabPeer.SOURCE_QR)
        assertThat(assertThrows(MeshClientError.TextTooLong::class.java) { c.sendEncrypted("a".repeat(1536), other) }.maxBytes).isEqualTo(1535)
        assertThat(c.sendEncrypted("a".repeat(1535), other).chunks).isEqualTo(8)
    }

    @Test
    fun `incoming text and node update`() = runTest {
        val (c, t) = ready()
        val d = MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("čau"))
        val p = MeshProtos.MeshPacket.newBuilder().setFrom(other.toInt()).setTo(me.toInt()).setId(42).setDecoded(d)
            .setRxSnr(9.5f).setRxRssi(-41).setPkiEncrypted(true).setHopStart(3).setHopLimit(2)
        val fr = fromRadio { setPacket(p) }
        t.inject(fr)
        t.inject(fr) // duplicate delivery is ignored
        val msgs = c.messages(Conversation.Direct(other))
        assertThat(msgs).hasSize(1)
        assertThat(msgs[0].text).isEqualTo("čau")
        assertThat(msgs[0].security).isEqualTo(MessageSecurity.MeshtasticPki)
        assertThat(msgs[0].outgoing).isFalse()
        assertThat(msgs[0].hops).isEqualTo(1)
        assertThat(c.node(other)?.rssi).isEqualTo(-41)
        assertThat(c.node(other)?.hopsAway).isEqualTo(1)
        assertThat(c.node(other)?.lastHeard).isNotNull()
    }

    @Test
    fun `incoming channel text uses the channel security`() = runTest {
        val (c, t) = ready()
        val d = MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFromUtf8("hi all"))
        t.inject(fromRadio { setPacket(MeshProtos.MeshPacket.newBuilder().setFrom(other.toInt()).setTo(-1).setId(9).setDecoded(d)) })
        val msgs = c.messages(Conversation.Channel(0))
        assertThat(msgs.single().security).isEqualTo(MessageSecurity.MeshtasticDefaultKey)
    }

    @Test
    fun `persistence across restart`() = runTest {
        val file = tmp.newFile("lora-state.json").also { it.delete() }
        val (c, _) = ready(store = JsonFileLabStateStore(file))
        c.sendText("ostane", Conversation.Channel(0))
        val card = PeerCard(other, LabIdentity.generate().publicKey, "@b:psst.pro", "Boris Čierny")
        c.link(card, LabPeer.SOURCE_MATRIX)
        c.sendEncrypted("tajné", other)
        c.markCardSent("@b:psst.pro")
        val c2 = MeshClient(FakeTransport(), JsonFileLabStateStore(file), { LabIdentity.generate() }, backgroundScope)
        assertThat(c2.labState.messages.map { it.text }).containsExactly("ostane", "tajné").inOrder()
        assertThat(c2.myNodeNum).isEqualTo(me)
        assertThat(c2.peer(other)?.card).isEqualTo(card)
        assertThat(c2.peer(other)?.sendCounter).isEqualTo(1)
        assertThat(c2.labState.cardsSentTo.keys).containsExactly("@b:psst.pro")
        assertThat(c2.labState.nodes).hasSize(2)
        assertThat(c2.labState.messages.last().security).isEqualTo(MessageSecurity.PsstE2E)
    }

    @Test
    fun `corrupt state file starts empty`() = runTest {
        val file = tmp.newFile("broken.json").also { it.writeText("{not json") }
        assertThat(JsonFileLabStateStore(file).load()).isEqualTo(LabState())
    }

    @Test
    fun `frame from an unknown sender is dropped`() = runTest {
        val (c, t) = ready()
        val d = MeshProtos.Data.newBuilder().setPortnum(PortNum.PRIVATE_APP).setPayload(ByteString.copyFrom(byteArrayOf(0xB1.toByte(), 0, 0, 0, 1, 0, 1, 2, 3)))
        t.inject(fromRadio { setPacket(MeshProtos.MeshPacket.newBuilder().setFrom(other.toInt()).setTo(me.toInt()).setId(5).setDecoded(d)) })
        assertThat(c.labState.messages).isEmpty()
        assertThat(c.lastEvent).isEqualTo(MeshEvent.FrameFromUnlinkedNode(other))
    }

    @Test
    fun `stop-and-wait pacing and end to end over a simulated mesh`() = runTest {
        // phone A (radio me) and phone B (radio other); the "air" copies packets between the fake radios and ACKs them
        val idA = LabIdentity.generate()
        val idB = LabIdentity.generate()
        val (a, ta) = ready(node = me, others = listOf(other), identity = idA)
        val (b, tb) = ready(node = other, others = listOf(me), identity = idB)
        a.link(b.myCard("@boris:psst.pro", "Boris")!!, LabPeer.SOURCE_MATRIX)
        b.link(a.myCard("@alica:psst.pro", "Alica")!!, LabPeer.SOURCE_QR)
        val air = mutableListOf<MeshProtos.MeshPacket>()
        var delivering = true
        fun wire(src: FakeTransport, srcNode: Long, dst: FakeTransport, dstNode: Long) {
            src.onSend = { tr ->
                if (tr.hasPacket() && tr.packet.to.u32() == dstNode) {
                    val p = tr.packet.toBuilder().setFrom(srcNode.toInt()).build()
                    air += p
                    backgroundScope.launch {
                        if (delivering) dst.inject(fromRadio { setPacket(p) })
                        src.inject(routing(p.id, from = dstNode, to = srcNode)) // ACK from the destination
                    }
                }
            }
        }
        wire(ta, me, tb, other)
        wire(tb, other, ta, me)

        val long = "Dlhá správa cez LoRa, šifrovaná psst. ".repeat(13) // ~500 B → 3 frames
        val sent = a.sendEncrypted(long, other)
        assertThat(sent.chunks).isEqualTo(3)
        assertThat(a.framesWaiting).isEqualTo(3) // stop-and-wait: one in flight, two queued
        assertThat(ta.packets).hasSize(1)
        runCurrent()
        assertThat(a.labState.messages.last().state).isEqualTo(DeliveryState.Delivered)
        assertThat(ta.packets).hasSize(3)
        assertThat(ta.packets.all { it.decoded.portnum == PortNum.PRIVATE_APP && it.wantAck && it.decoded.payload.size() <= 200 }).isTrue()
        // nobody else can read the air: payload bytes do not contain the text
        assertThat(air.none { it.decoded.payload.toStringUtf8().contains("Dlhá") }).isTrue()
        val got = b.messages(Conversation.Direct(me))
        assertThat(got).hasSize(1)
        assertThat(got[0].text).isEqualTo(long)
        assertThat(got[0].security).isEqualTo(MessageSecurity.PsstE2E)
        assertThat(got[0].chunks).isEqualTo(3)

        // reply B → A
        b.sendEncrypted("Prijaté ✅", me)
        runCurrent()
        assertThat(a.messages(Conversation.Direct(other)).any { !it.outgoing && it.text == "Prijaté ✅" }).isTrue()

        // replay: re-inject the first frame A sent → rejected, no new message at B
        val before = b.labState.messages.size
        tb.inject(fromRadio { setPacket(air[0].toBuilder().setId(999)) })
        assertThat(b.labState.messages).hasSize(before)
        assertThat(b.lastLog.any { it.contains("replayed") }).isTrue()
        assertThat(b.lastEvent).isInstanceOf(MeshEvent.ReplayRejected::class.java)

        // counter persisted per peer
        assertThat(a.peer(other)?.sendCounter).isEqualTo(1)
        assertThat(b.peer(me)?.sendCounter).isEqualTo(1)
        delivering = false
    }

    @Test
    fun `frame gap delays the next frame`() = runTest {
        val (c, t) = ready()
        c.frameGapMs = 1_000
        c.link(PeerCard(other, LabIdentity.generate().publicKey, null, "B"), LabPeer.SOURCE_QR)
        c.sendEncrypted("q".repeat(400), other) // 3 frames
        assertThat(t.packets).hasSize(1)
        t.inject(routing(t.packets[0].id, from = other, to = me))
        assertThat(t.packets).hasSize(1)
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Sent) // 1 of 3 acked
        advanceTimeBy(1_001)
        assertThat(t.packets).hasSize(2)
    }

    @Test
    fun `routing error of a frame drops the rest of the message`() = runTest {
        val (c, t) = ready()
        c.link(PeerCard(other, LabIdentity.generate().publicKey, null, "B"), LabPeer.SOURCE_QR)
        c.sendEncrypted("q".repeat(400), other)
        t.inject(routing(t.packets[0].id, from = me, to = me, error = MeshProtos.Routing.Error.NO_ROUTE))
        runCurrent()
        assertThat(t.packets).hasSize(1)
        assertThat(c.framesWaiting).isEqualTo(0)
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Failed(FailReason.Routing("NO_ROUTE")))
    }

    @Test
    fun `frame without any report is replaced after 75 s, message fails after 120 s`() = runTest {
        val (c, t) = ready()
        c.link(PeerCard(other, LabIdentity.generate().publicKey, null, "B"), LabPeer.SOURCE_QR)
        c.sendEncrypted("q".repeat(200), other) // 2 frames
        assertThat(t.packets).hasSize(1)
        advanceTimeBy(MeshClient.FRAME_TIMEOUT_MS + MeshClient.TIMEOUT_CHECK_MS + 1)
        assertThat(t.packets).hasSize(2) // second frame went out without the ACK of the first
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Queued)
        advanceTimeBy(MeshClient.ACK_TIMEOUT_MS)
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Failed(FailReason.AckTimeout(120)))
    }

    @Test
    fun `120 s timeout for direct messages, broadcast only fails when never reported`() = runTest {
        val (c, t) = ready()
        val direct = c.sendText("dm", Conversation.Direct(other))
        val sentBroadcast = c.sendText("all", Conversation.Channel(0))
        t.inject(routing(t.packets.last().id, from = me, to = me)) // broadcast transmitted
        val silentBroadcast = c.sendText("all 2", Conversation.Channel(0))
        advanceTimeBy(MeshClient.ACK_TIMEOUT_MS - MeshClient.TIMEOUT_CHECK_MS)
        assertThat(c.message(direct.id)?.state).isEqualTo(DeliveryState.Queued)
        advanceTimeBy(2 * MeshClient.TIMEOUT_CHECK_MS + 1)
        assertThat(c.message(direct.id)?.state).isEqualTo(DeliveryState.Failed(FailReason.AckTimeout(120)))
        assertThat(c.message(sentBroadcast.id)?.state).isEqualTo(DeliveryState.Sent)
        assertThat(c.message(silentBroadcast.id)?.state).isEqualTo(DeliveryState.Failed(FailReason.NotSent))
    }

    @Test
    fun `losing the radio fails queued messages and clears the frame queue`() = runTest {
        val (c, t) = ready()
        c.link(PeerCard(other, LabIdentity.generate().publicKey, null, "B"), LabPeer.SOURCE_QR)
        c.sendEncrypted("q".repeat(400), other)
        t.onStateChange?.invoke(TransportState.Disconnected("gone"))
        assertThat(c.state).isEqualTo(ClientState.Disconnected("gone"))
        assertThat(c.framesWaiting).isEqualTo(0)
        assertThat(c.labState.messages.last().state).isEqualTo(DeliveryState.Failed(FailReason.ConnectionLost))
        assertThrows(MeshClientError.NotReady::class.java) { c.sendText("x", Conversation.Channel(0)) }
    }

    @Test
    fun `relink with a new key resets counters, the same Matrix user on another node replaces the binding`() = runTest {
        val (c, _) = ready()
        val k1 = LabIdentity.generate()
        val k2 = LabIdentity.generate()
        c.link(PeerCard(other, k1.publicKey, "@b:psst.pro", "B"), LabPeer.SOURCE_MATRIX)
        c.sendEncrypted("1", other)
        assertThat(c.peer(other)?.sendCounter).isEqualTo(1)
        c.link(PeerCard(other, k1.publicKey, "@b:psst.pro", "B2"), LabPeer.SOURCE_MATRIX)
        assertThat(c.peer(other)?.sendCounter).isEqualTo(1) // same key: counter kept
        c.link(PeerCard(other, k2.publicKey, "@b:psst.pro", "B"), LabPeer.SOURCE_MATRIX)
        assertThat(c.peer(other)?.sendCounter).isEqualTo(0)
        c.link(PeerCard(77, k2.publicKey, "@b:psst.pro", "B"), LabPeer.SOURCE_MATRIX)
        assertThat(c.peer(other)).isNull()
        assertThat(c.peer(77)).isNotNull()
        c.unlink(77)
        assertThat(c.labState.peers).isEmpty()
    }

    @Test
    fun `Matrix card intake — only from its own sender, newer than the binding`() = runTest {
        var now = 1_000_000L
        val (c, _) = readyClient(backgroundScope, { now }, me, listOf(other))
        val key = LabIdentity.generate()
        val card = PeerCard(other, key.publicKey, "@boris:psst.pro", "Boris")
        val body = "🔗 psst: LoRa link\n${card.encoded}\n(psst)"
        // somebody else forwarding Boris' card is ignored
        assertThat(c.receivedMatrixMessage(body, "@eve:psst.pro", false, now)).isNull()
        // own message ignored
        assertThat(c.receivedMatrixMessage(body, "@boris:psst.pro", true, now)).isNull()
        // a text without a card
        assertThat(c.receivedMatrixMessage("hello", "@boris:psst.pro", false, now)).isNull()
        // Boris himself
        assertThat(c.receivedMatrixMessage(body, "@boris:psst.pro", false, now)?.card).isEqualTo(card)
        assertThat(c.peer(other)?.source).isEqualTo(LabPeer.SOURCE_MATRIX)
        // the same card again: nothing changes
        assertThat(c.receivedMatrixMessage(body, "@boris:psst.pro", false, now + 5)).isNull()
        // an older card (scrolling back in history) does not replace the newer binding
        val oldCard = PeerCard(other + 1, LabIdentity.generate().publicKey, "@boris:psst.pro", "Boris old")
        assertThat(c.receivedMatrixMessage(oldCard.encoded, "@boris:psst.pro", false, now - 10_000)).isNull()
        assertThat(c.peer("@boris:psst.pro")?.card).isEqualTo(card)
        // a newer card (new phone / new radio) replaces it
        now += 60_000
        val newCard = PeerCard(other + 2, LabIdentity.generate().publicKey, "@boris:psst.pro", "Boris new")
        assertThat(c.receivedMatrixMessage(newCard.encoded, "@boris:psst.pro", false, now)?.card).isEqualTo(newCard)
        assertThat(c.peer(other)).isNull()
        // card message JSON
        val json = LoRaCardMessage.contentJson(card, body)
        assertThat(json).contains("\"msgtype\":\"m.text\"")
        assertThat(json).contains("\"eu.macet.psst.lab.lora_card\":\"${card.encoded}\"")
    }

    @Test
    fun `scanned card links with source qr`() = runTest {
        val (c, _) = ready()
        val card = PeerCard(other, LabIdentity.generate().publicKey, null, "")
        assertThat(c.linkScanned("garbage")).isNull()
        assertThat(c.linkScanned(" ${card.encoded} ")).isEqualTo(card)
        assertThat(c.peer(other)?.source).isEqualTo(LabPeer.SOURCE_QR)
    }

    @Test
    fun `client never sends admin messages`() = runTest {
        val (c, t) = ready()
        c.sendText("x", Conversation.Channel(0))
        c.requestConfig()
        advanceTimeBy(MeshClient.HEARTBEAT_MS * 2)
        assertThat(t.packets.none { it.decoded.portnum == PortNum.ADMIN_APP }).isTrue()
    }
}
