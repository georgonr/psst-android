/*
 * PSST (D99): shared iOS ↔ Android test vectors for the psst LoRa E2E format (psst-lora-vectors-v1.json, copied
 * unchanged from the iOS repo, TestVectors/). Every key, frame, card, replay step and tampering case byte-for-byte.
 * Decrypting the iOS frames here is the "iOS → Android" direction of the interoperability check.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

class VectorTest {
    private val raw = javaClass.getResourceAsStream("/psst-lora-vectors-v1.json")!!.readBytes()
    private val v = Json.parseToJsonElement(String(raw, Charsets.UTF_8)).jsonObject

    private fun identity(k: String) = v["identities"]!!.jsonObject[k]!!.jsonObject
    private fun id(k: String) = LabIdentity(hexToBytes(identity(k)["privateKey"]!!.jsonPrimitive.content))
    private fun node(k: String) = identity(k)["node"]!!.jsonPrimitive.long
    private fun card(k: String) = PeerCard(node(k), hexToBytes(identity(k)["publicKey"]!!.jsonPrimitive.content), null, k)
    private val messages get() = v["messages"]!!.jsonArray.map { it.jsonObject }

    @Test
    fun `vector file is the shared v1 file, unchanged`() {
        assertThat(v["format"]!!.jsonPrimitive.content).isEqualTo("psst-lora-e2e-v1")
        val sha1 = MessageDigest.getInstance("SHA-1").digest(raw).toHex()
        assertThat(sha1).isEqualTo("728bb23700e4314b5574578f59dde6a3c3defe18")
    }

    @Test
    fun `public keys derive from the private keys`() {
        for (k in listOf("a", "b")) {
            assertThat(id(k).publicKey.toHex()).isEqualTo(identity(k)["publicKey"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `direction keys match`() {
        val keys = v["directionKeys"]!!.jsonObject
        for ((from, to) in listOf("a" to "b", "b" to "a")) {
            val f = id(from)
            val t = id(to)
            val key = LabCrypto.directionKey(f, f.publicKey, node(from), t.publicKey, node(to), t.publicKey)
            assertThat(key.toHex()).isEqualTo(keys["$from->$to"]!!.jsonPrimitive.content)
            // the receiver derives the same key from its side
            val recv = LabCrypto.directionKey(t, f.publicKey, node(from), t.publicKey, node(to), f.publicKey)
            assertThat(recv.toHex()).isEqualTo(keys["$from->$to"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `sealing reproduces every iOS frame byte for byte`() {
        for (m in messages) {
            val from = m["from"]!!.jsonPrimitive.content
            val to = m["to"]!!.jsonPrimitive.content
            val frames = LabCrypto.seal(
                text = m["text"]!!.jsonPrimitive.content,
                counter = m["counter"]!!.jsonPrimitive.long,
                identity = id(from),
                myNode = node(from),
                peer = card(to),
                maxChunks = 16,
            )
            val expected = m["frames"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertThat(frames.map { it.toHex() }).containsExactlyElementsIn(expected).inOrder()
            assertThat(frames.all { it.size <= LabFormat.MAX_FRAME_BYTES }).isTrue()
        }
    }

    @Test
    fun `iOS frames decrypt and reassemble on Android (reverse order)`() {
        for (m in messages) {
            val from = m["from"]!!.jsonPrimitive.content
            val to = m["to"]!!.jsonPrimitive.content
            val inbox = LabInbox()
            var r: LabInbox.Result? = null
            for (fr in m["frames"]!!.jsonArray.reversed()) {
                r = inbox.receive(hexToBytes(fr.jsonPrimitive.content), card(from), id(to), node(to))
            }
            assertThat(r).isEqualTo(
                LabInbox.Result.Message(m["text"]!!.jsonPrimitive.content, m["counter"]!!.jsonPrimitive.long, m["frames"]!!.jsonArray.size)
            )
        }
    }

    @Test
    fun `cards parse and re-encode identically`() {
        for (c in v["cards"]!!.jsonArray.map { it.jsonObject }) {
            val encoded = c["encoded"]!!.jsonPrimitive.content
            val parsed = PeerCard.find("text before $encoded after")!!
            assertThat(parsed.encoded).isEqualTo(encoded)
            assertThat(parsed.nodeNum).isEqualTo(c["node"]!!.jsonPrimitive.long)
            assertThat(parsed.publicKey.toHex()).isEqualTo(c["publicKey"]!!.jsonPrimitive.content)
            assertThat(parsed.matrixUserId).isEqualTo((c["matrixUserID"] as? kotlinx.serialization.json.JsonPrimitive)?.content)
            assertThat(parsed.name).isEqualTo(c["name"]!!.jsonPrimitive.content)
            // and building the card on Android gives the same text
            val built = PeerCard(parsed.nodeNum, parsed.publicKey, parsed.matrixUserId, parsed.name)
            assertThat(built.encoded).isEqualTo(encoded)
        }
    }

    @Test
    fun `replay window steps`() {
        var w = ReplayWindow()
        for (s in v["replay"]!!.jsonArray.map { it.jsonObject }) {
            val c = s["counter"]!!.jsonPrimitive.long
            val accept = s["accept"]!!.jsonPrimitive.boolean
            assertWithMessage("replay step $c").that(w.isFresh(c)).isEqualTo(accept)
            if (accept) w = w.mark(c)
        }
    }

    @Test
    fun `tampered frames are never accepted`() {
        for (t in v["tampered"]!!.jsonArray.map { it.jsonObject }) {
            val inbox = LabInbox()
            var r: LabInbox.Result? = null
            var failed = false
            for (fr in t["frames"]!!.jsonArray) {
                try {
                    r = inbox.receive(hexToBytes(fr.jsonPrimitive.content), card("a"), id("b"), node("b"))
                } catch (e: LabCryptoError) {
                    failed = true
                }
            }
            if (r is LabInbox.Result.Message) fail("tampered accepted: ${t["description"]}")
            assertWithMessage(t["description"].toString()).that(failed).isTrue()
        }
    }

    @Test
    fun `vectors keep the documented sizes`() {
        val max = messages.first { it["counter"]!!.jsonPrimitive.int == 3 }
        assertThat(max["frames"]!!.jsonArray.size).isEqualTo(8)
        assertThat(max["text"]!!.jsonPrimitive.content.toByteArray().size).isEqualTo(LabFormat.maxTextBytes())
        assertThat((v as JsonObject).keys).containsAtLeast("identities", "directionKeys", "messages", "cards", "replay", "tampered")
    }
}
