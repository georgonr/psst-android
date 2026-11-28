/*
 * PSST (D99): real-device test of the psst LoRa communication layer (the same MeshClient the app uses) over a serial
 * port — the Android counterpart of `psst-mesh test` on iOS/macOS. Opt-in only, never part of the normal test run:
 *
 *   ./gradlew :libraries:psstmesh:serialDeviceTest -Pport=/dev/cu.usbserial-0001 -Pto='!ea251718' \
 *       -Preport=/path/android-serial-test.md -Pframes=/path/android-sent-frames.json [-PmeshState=/path/state-dir]
 *
 * Checks: connect (want_config → config_complete), own node, region set, node DB, channel 0 broadcast, direct text with
 * the node's ACK, psst E2E single-frame and multi-frame message with every frame ACKed. The E2E messages use the fixed
 * TEST identities of the shared vectors file: identity "a" for this side, identity "b" for the peer (so the iOS side
 * can decode the logged frames). Each psst message sent is logged (hex of the exact on-air payloads) to --frames.
 * The tool never changes radio settings (only want_config, heartbeat and mesh packets are written).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh.serial

import io.element.android.libraries.psstmesh.ClientState
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.DeliveryState
import io.element.android.libraries.psstmesh.JsonFileLabStateStore
import io.element.android.libraries.psstmesh.LabIdentity
import io.element.android.libraries.psstmesh.LabInbox
import io.element.android.libraries.psstmesh.LoRaMessage
import io.element.android.libraries.psstmesh.MeshClient
import io.element.android.libraries.psstmesh.MeshNode
import io.element.android.libraries.psstmesh.MeshTransport
import io.element.android.libraries.psstmesh.MessageSecurity
import io.element.android.libraries.psstmesh.PeerCard
import io.element.android.libraries.psstmesh.hexToBytes
import io.element.android.libraries.psstmesh.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.Portnums.PortNum
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/** Records the payload of every PRIVATE_APP packet written to the radio (the exact psst frames on air). */
private class RecordingTransport(val inner: MeshTransport) : MeshTransport by inner {
    val sentFrames = ConcurrentHashMap<Long, ByteArray>()
    override fun send(toRadio: ByteArray) {
        val tr = MeshProtos.ToRadio.parseFrom(toRadio)
        if (tr.hasPacket() && tr.packet.decoded.portnum == PortNum.PRIVATE_APP) {
            sentFrames[tr.packet.id.toLong() and 0xFFFF_FFFFL] = tr.packet.decoded.payload.toByteArray()
        }
        inner.send(toRadio)
    }
}

private class DeviceTest(private val opts: Map<String, String>) {
    private val report = mutableListOf<String>()
    private var failures = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val frameLog = mutableListOf<kotlinx.serialization.json.JsonObject>()
    private lateinit var client: MeshClient
    private lateinit var recorder: RecordingTransport

    private fun out(s: String) {
        println(s)
        report += s
    }

    private fun check(ok: Boolean, what: String) {
        out("${if (ok) "PASS" else "FAIL"}  $what")
        if (!ok) failures++
    }

    private fun waitFor(seconds: Int, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (cond()) return true
            Thread.sleep(200)
        }
        return cond()
    }

    private fun waitFinal(id: String, seconds: Int): LoRaMessage? {
        waitFor(seconds) {
            val m = client.message(id) ?: return@waitFor false
            if (m.conversation is Conversation.Direct) m.state.isFinal else m.state != DeliveryState.Queued
        }
        return client.message(id)
    }

    private fun describe(m: LoRaMessage?): String = m?.let {
        "${it.state} (packets ${it.packetIds.size}, acked by node ${it.ackedPacketIds.size}, relayed ${it.relayedPacketIds.size})"
    } ?: "missing"

    fun run(): Int {
        val port = opts["port"] ?: "/dev/cu.usbserial-0001"
        val vectors = Json.parseToJsonElement(File(opts["vectors"] ?: "src/test/resources/psst-lora-vectors-v1.json").readText()).jsonObject
        val ids = vectors["identities"]!!.jsonObject
        val idA = LabIdentity(hexToBytes(ids["a"]!!.jsonObject["privateKey"]!!.jsonPrimitive.content))
        val idB = LabIdentity(hexToBytes(ids["b"]!!.jsonObject["privateKey"]!!.jsonPrimitive.content))
        val stateDir = File(opts["meshState"] ?: (System.getProperty("java.io.tmpdir") + "/psst-android-mesh"))
        stateDir.mkdirs()

        out("# psst Android — LoRa serial device test ${Instant.now()}")
        out("communication layer: libraries/psstmesh (same MeshClient as the app); port $port; state ${stateDir.absolutePath}")
        val serial = SerialTransport(port)
        if (opts["debug"] != null) serial.onDebugLine = { println("  [radio] $it") }
        recorder = RecordingTransport(serial)
        client = MeshClient(recorder, JsonFileLabStateStore(File(stateDir, "lora-state.json")), { idA }, scope)
        client.onEvent = { println("  · $it") }
        client.onIncomingMessage = { m -> println("  ← [${m.security}] ${MeshNode.userId(m.fromNode)} ${m.conversation}: ${m.text}") }
        client.connect()
        val ok = waitFor(40) { client.state == ClientState.Ready }
        check(ok, "connect over serial ($port), want_config → config_complete (state ${client.state})")
        if (!ok) return finish()
        printInfo()
        check(client.myNodeNum != null, "my_info: own node number ${client.myNodeNum?.let(MeshNode::userId)}")
        check(client.region != null && client.region != "UNSET", "LoRa region is set (${client.region})")
        val me = client.myNodeNum!!
        val others = client.labState.nodes.values.filter { it.num != me }
        check(others.isNotEmpty(), "node DB contains other nodes (${others.size})")
        val target = MeshNode.parse(opts["to"]) ?: others.maxByOrNull { it.lastHeard ?: 0 }?.num
        if (target == null) {
            out("no second node known — cannot test direct messages")
            return finish()
        }
        out("target node: ${MeshNode.userId(target)} ${client.node(target)?.longName.orEmpty()}")

        if (opts["skipPlain"] == null) {
            // 1. channel broadcast
            runCatching {
                val m = client.sendText("psst Android test: channel ${System.currentTimeMillis() / 1000 % 10000}", Conversation.Channel(0))
                val r = waitFinal(m.id, 90)
                check(r?.state == DeliveryState.Sent || r?.state == DeliveryState.Delivered, "channel 0 broadcast: ${describe(r)}")
            }.onFailure { check(false, "channel broadcast: $it") }

            // 2. plain direct message with ACK of the node
            runCatching {
                val m = client.sendText("psst Android test: direct message", Conversation.Direct(target))
                val r = waitFinal(m.id, 150)
                check(r?.state == DeliveryState.Delivered, "direct text to ${MeshNode.userId(target)} with ACK from the node: ${describe(r)}")
            }.onFailure { check(false, "direct text: $it") }
        }

        // 3. psst E2E with the fixed test identities: this side = vectors "a", peer (the target node) = vectors "b".
        //    The target radio does not run psst; it only ACKs the PRIVATE_APP frames, it cannot read them.
        val peerCard = PeerCard(target, idB.publicKey, null, "test peer (vectors b)")
        client.link(peerCard, "test")
        // Counters grow with the wall clock (seconds since 2023-11-14), so the vector counters (1, 2, 3, 70000) and
        // the counters of earlier runs are never reused with the fixed test keys, even with a fresh state directory.
        client.reserveCounters(target, System.currentTimeMillis() / 1000 - 1_700_000_000)
        val myCard = PeerCard(me, idA.publicKey, null, "me (vectors a)")
        val cases = listOf(
            "single-frame" to "Ahoj z Androidu, toto je šifrovaná správa psst 🔒",
            "multi-frame" to "Dlhšia šifrovaná správa psst z Androidu rozdelená na viac LoRa paketov. ".repeat(7),
        )
        for ((label, text) in cases) {
            runCatching {
                val m = client.sendEncrypted(text, target)
                val counter = client.peer(target)!!.sendCounter
                out("sent psst E2E $label: counter $counter, ${text.toByteArray().size} B → ${m.chunks} frame(s)")
                val r = waitFinal(m.id, 300)
                check(
                    r?.state == DeliveryState.Delivered,
                    "psst E2E $label (${m.chunks} frame(s)) to ${MeshNode.userId(target)}, all frames ACKed: ${describe(r)}"
                )
                val frames = m.packetIds.mapNotNull { recorder.sentFrames[it] }
                check(frames.size == m.chunks, "$label: all ${m.chunks} frames handed to the radio (${frames.size})")
                frameLog += buildJsonObject {
                    put("counter", counter)
                    put("from", me)
                    put("to", target)
                    put("text", text)
                    put("frames", buildJsonArray { frames.forEach { add(JsonPrimitive(it.toHex())) } })
                    put("result", r?.state?.toString() ?: "missing")
                }
                writeFrames()
                // the frames that went on air decrypt with the peer's key (what the other phone does)
                val inbox = LabInbox()
                var res: LabInbox.Result? = null
                for (f in frames.reversed()) res = inbox.receive(f, myCard, idB, target)
                check(
                    res == LabInbox.Result.Message(text, counter, frames.size),
                    "peer side (identity b) reassembles + decrypts the $label message from the on-air frames"
                )
            }.onFailure { check(false, "psst E2E $label: $it") }
        }

        // 4. iOS → Android: the frames iOS produced (vectors file, b → a) decrypt with this side's identity
        val bToA = vectors["messages"]!!.jsonArray.map { it.jsonObject }.filter { it["from"]!!.jsonPrimitive.content == "b" }
        val cardB = PeerCard(ids["b"]!!.jsonObject["node"]!!.jsonPrimitive.long, idB.publicKey, null, "b")
        val nodeA = ids["a"]!!.jsonObject["node"]!!.jsonPrimitive.long
        val decoded = bToA.all { m ->
            val inbox = LabInbox()
            var res: LabInbox.Result? = null
            for (f in (m["frames"] as JsonArray).reversed()) res = inbox.receive(hexToBytes(f.jsonPrimitive.content), cardB, idA, nodeA)
            (res as? LabInbox.Result.Message)?.text == m["text"]!!.jsonPrimitive.content
        }
        check(decoded, "iOS → Android: ${bToA.size} iOS-made messages (b → a, vectors file) decrypt on the JVM")
        out("SKIP  receiving a psst E2E message over the air — the second radio has no psst client")
        val e2e = client.messages(Conversation.Direct(target)).count { it.security == MessageSecurity.PsstE2E }
        out("psst E2E messages to ${MeshNode.userId(target)} in the state: $e2e")
        return finish()
    }

    private fun printInfo() {
        val myNode = client.myNode
        out(
            "my node: ${client.myNodeNum?.let(
                MeshNode::userId
            )} ${myNode?.longName.orEmpty()} (${myNode?.hwModel.orEmpty()}), firmware ${client.firmwareVersion}"
        )
        out("region: ${client.region}, preset ${client.modemPreset}")
        for (ch in client.channels.values.sortedBy { it.index }) {
            val kind = when (ch.security) {
                MessageSecurity.None -> "no encryption"
                MessageSecurity.MeshtasticDefaultKey -> "default published key (AQ==)"
                else -> "own key ${ch.pskLength * 8}-bit"
            }
            out("channel ${ch.index} ${ch.role} '${ch.name.ifEmpty { "(preset name)" }}': $kind")
        }
        val nodes = client.labState.nodes.values.filter { it.num != client.myNodeNum }.sortedByDescending { it.lastHeard ?: 0 }
        out("nodes (${nodes.size} besides mine):")
        for (n in nodes) {
            out(
                "  ${n.userId} ${n.longName.ifEmpty { "?" }} [${n.shortName}] ${n.hwModel} last heard ${n.lastHeard?.let {
                    Instant.ofEpochMilli(
                    it
                )
                } ?: "—"} " +
                    "snr ${n.snr ?: "—"} hops ${n.hopsAway ?: "—"} pki ${if (n.hasPkiKey) "yes" else "no"}${n.batteryLevel?.let { " battery $it%" }.orEmpty()}"
            )
        }
    }

    private fun writeFrames() {
        val path = opts["frames"] ?: return
        File(path).writeText(Json { prettyPrint = true }.encodeToString(JsonArray.serializer(), JsonArray(frameLog)))
    }

    private fun finish(): Int {
        out("result: ${if (failures == 0) "ALL PASSED" else "$failures FAILED"}")
        opts["report"]?.let { File(it).writeText(report.joinToString("\n") + "\n") }
        writeFrames()
        runCatching { client.disconnect() }
        runCatching { client.close() }
        scope.cancel()
        return if (failures == 0) 0 else 1
    }
}

fun main(args: Array<String>) {
    val opts = args.filter { it.startsWith("--") }.associate { a ->
        val kv = a.removePrefix("--").split("=", limit = 2)
        kv[0] to (kv.getOrNull(1) ?: "")
    }
    val code = DeviceTest(opts).run()
    exitProcess(code)
}
