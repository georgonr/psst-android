/*
 * PSST (D99): decode a file of on-air psst LoRa frames logged by another client (the Android counterpart of
 * `psst-mesh decode` on iOS/macOS) — used to check that frames iOS sent through a real radio decrypt on the JVM.
 *
 *   ./gradlew :libraries:psstmesh:decodeFrames -Pframes=/path/ios-sent-frames.json [-Pvectors=/path/vectors.json]
 *
 * The frames file is a JSON array of {counter, from, to, text, frames: [hex…]}; sender and recipient must be the TEST
 * identities "a"/"b" of the shared vectors file. Frames are fed in reverse order (reassembly must not depend on order).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh.serial

import io.element.android.libraries.psstmesh.LabIdentity
import io.element.android.libraries.psstmesh.LabInbox
import io.element.android.libraries.psstmesh.PeerCard
import io.element.android.libraries.psstmesh.hexToBytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val opts = args.filter { it.startsWith("--") }.associate { a ->
        val kv = a.removePrefix("--").split("=", limit = 2)
        kv[0] to (kv.getOrNull(1) ?: "")
    }
    val vectors = Json.parseToJsonElement(File(opts["vectors"] ?: "src/test/resources/psst-lora-vectors-v1.json").readText()).jsonObject
    val ids = vectors["identities"]!!.jsonObject.mapValues { (_, v) ->
        val o = v.jsonObject
        Pair(LabIdentity(hexToBytes(o["privateKey"]!!.jsonPrimitive.content)), o["node"]!!.jsonPrimitive.long)
    }
    val messages = Json.parseToJsonElement(File(opts["frames"] ?: error("--frames=<file> is required")).readText()).jsonArray
    var failures = 0
    for (m in messages.map { it.jsonObject }) {
        val from = m["from"]!!.jsonPrimitive.long
        val to = m["to"]!!.jsonPrimitive.long
        val sender = ids.values.firstOrNull { it.second == from }
        val recipient = ids.values.firstOrNull { it.second == to }
        val counter = m["counter"]!!.jsonPrimitive.long
        if (sender == null || recipient == null) {
            println("FAIL  counter $counter: sender/recipient are not the vectors' test identities"); failures++; continue
        }
        val card = PeerCard(from, sender.first.publicKey, null, "sender")
        val inbox = LabInbox()
        var res: LabInbox.Result? = null
        val frames = m["frames"]!!.jsonArray.map { hexToBytes(it.jsonPrimitive.content) }
        for (f in frames.reversed()) res = inbox.receive(f, card, recipient.first, to)
        val text = m["text"]!!.jsonPrimitive.content
        if ((res as? LabInbox.Result.Message)?.text == text && res.counter == counter) {
            println("PASS  decoded counter $counter, ${frames.size} frame(s), ${text.toByteArray().size} B: ${text.take(40)}…")
        } else {
            println("FAIL  counter $counter: $res"); failures++
        }
    }
    println("result: ${if (failures == 0) "ALL PASSED" else "$failures FAILED"}")
    exitProcess(if (failures == 0) 0 else 1)
}
