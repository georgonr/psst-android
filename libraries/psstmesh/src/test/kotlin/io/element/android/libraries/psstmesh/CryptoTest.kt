/*
 * PSST (D99): psst LoRa E2E crypto, chunking, reassembly, replay protection, peer cards, stream framing
 * (same cases as the iOS CryptoTests / FramingTests).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test

private class Pair {
    val a = LabIdentity.generate()
    val b = LabIdentity.generate()
    val nodeA = 0xBD46_0DF0L
    val nodeB = 0xEA25_1718L
    val cardA get() = PeerCard(nodeA, a.publicKey, "@alica:psst.pro", "Alica")
    val cardB get() = PeerCard(nodeB, b.publicKey, "@boris:psst.pro", "Boris")
    fun seal(t: String, c: Long = 1) = LabCrypto.seal(t, c, a, nodeA, cardB)
    fun receiveAll(frames: List<ByteArray>, inbox: LabInbox): LabInbox.Result? {
        var r: LabInbox.Result? = null
        for (f in frames) r = inbox.receive(f, cardA, b, nodeB)
        return r
    }
}

class CryptoTest {
    @Test
    fun `single frame round trip`() {
        val p = Pair()
        val frames = p.seal("Ahoj 👋")
        assertThat(frames).hasSize(1)
        assertThat(frames[0].size).isEqualTo(6 + 1 + "Ahoj 👋".toByteArray().size + 16)
        assertThat(p.receiveAll(frames, LabInbox())).isEqualTo(LabInbox.Result.Message("Ahoj 👋", 1, 1))
    }

    @Test
    fun `chunked round trip in any order and size limit`() {
        val p = Pair()
        val text = "Príliš žltučký kôň úpel ďábelské ódy. ".repeat(30) // ~1.2 kB with diacritics
        val frames = p.seal(text, 7)
        assertThat(frames.size).isEqualTo((text.toByteArray().size + 17 + 193) / 194)
        assertThat(frames.all { it.size <= LabFormat.MAX_FRAME_BYTES }).isTrue()
        repeat(5) { round ->
            val inbox = LabInbox()
            var last: LabInbox.Result? = null
            frames.shuffled(kotlin.random.Random(round)).forEachIndexed { i, f ->
                last = inbox.receive(f, p.cardA, p.b, p.nodeB)
                if (i < frames.size - 1) assertThat(last).isEqualTo(LabInbox.Result.Incomplete(i + 1, frames.size))
            }
            assertThat(last).isEqualTo(LabInbox.Result.Message(text, 7, frames.size))
        }
    }

    @Test
    fun `duplicate chunk is ignored and the message still completes`() {
        val p = Pair()
        val frames = p.seal("x".repeat(500))
        val inbox = LabInbox()
        inbox.receive(frames[0], p.cardA, p.b, p.nodeB)
        assertThat(inbox.receive(frames[0], p.cardA, p.b, p.nodeB)).isEqualTo(LabInbox.Result.DuplicateFrame)
        inbox.receive(frames[2], p.cardA, p.b, p.nodeB)
        assertThat(inbox.receive(frames[2], p.cardA, p.b, p.nodeB)).isEqualTo(LabInbox.Result.DuplicateFrame)
        assertThat(inbox.receive(frames[1], p.cardA, p.b, p.nodeB)).isEqualTo(LabInbox.Result.Message("x".repeat(500), 1, 3))
    }

    @Test
    fun `too long is rejected`() {
        val p = Pair()
        val max = LabFormat.maxTextBytes()
        assertThat(max).isEqualTo(8 * 194 - 17)
        assertThat(max).isEqualTo(1535)
        assertThat(p.seal("a".repeat(max))).hasSize(8)
        val e = assertThrows(LabCryptoError.MessageTooLong::class.java) { p.seal("a".repeat(max + 1)) }
        assertThat(e.maxBytes).isEqualTo(max)
    }

    @Test
    fun `tampered frame fails authentication`() {
        val p = Pair()
        for (position in listOf(7, 6, 1, 5)) { // ciphertext, first body byte, counter (AAD + nonce), chunk byte (AAD)
            val frames = p.seal("tajné").map { it.copyOf() }
            frames[0][position] = (frames[0][position].toInt() xor 0x01).toByte()
            val r = runCatching { p.receiveAll(frames, LabInbox()) }.getOrNull()
            if (r is LabInbox.Result.Message) fail("tampered frame at $position was accepted")
        }
    }

    @Test
    fun `other key cannot read and a forged sender fails`() {
        val p = Pair()
        val frames = p.seal("len pre Borisa")
        val eve = LabIdentity.generate()
        assertThrows(LabCryptoError.AuthenticationFailed::class.java) { LabInbox().receive(frames[0], p.cardA, eve, p.nodeB) }
        // somebody posing as Alica (her node number, but Eve's key)
        val forged = LabCrypto.seal("som Alica", 1, eve, p.nodeA, p.cardB)
        assertThrows(LabCryptoError.AuthenticationFailed::class.java) { p.receiveAll(forged, LabInbox()) }
    }

    @Test
    fun `reflected frame is rejected`() {
        // A→B frame sent back to A as if it came from B: different direction key → fails
        val p = Pair()
        val frames = p.seal("ping")
        assertThrows(LabCryptoError.AuthenticationFailed::class.java) { LabInbox().receive(frames[0], p.cardB, p.a, p.nodeA) }
    }

    @Test
    fun `replay is rejected, also after a restart`() {
        val p = Pair()
        val m1 = p.seal("prvá", 1)
        val m2 = p.seal("druhá", 2)
        val inbox = LabInbox()
        p.receiveAll(m1, inbox)
        p.receiveAll(m2, inbox)
        assertThat(assertThrows(LabCryptoError.Replayed::class.java) { p.receiveAll(m1, inbox) }.counter).isEqualTo(1)
        assertThat(assertThrows(LabCryptoError.Replayed::class.java) { p.receiveAll(m2, inbox) }.counter).isEqualTo(2)
        val restarted = LabInbox(inbox.windows)
        assertThat(assertThrows(LabCryptoError.Replayed::class.java) { p.receiveAll(m2, restarted) }.counter).isEqualTo(2)
    }

    @Test
    fun `out of order within the window is accepted`() {
        val p = Pair()
        val inbox = LabInbox()
        p.receiveAll(p.seal("10", 10), inbox)
        assertThat(p.receiveAll(p.seal("9", 9), inbox)).isEqualTo(LabInbox.Result.Message("9", 9, 1))
        p.receiveAll(p.seal("100", 100), inbox)
        assertThat(assertThrows(LabCryptoError.Replayed::class.java) { p.receiveAll(p.seal("30", 30), inbox) }.counter).isEqualTo(30)
        assertThat(p.receiveAll(p.seal("40", 40), inbox)).isEqualTo(LabInbox.Result.Message("40", 40, 1))
    }

    @Test
    fun `failed message does not burn the counter`() {
        val p = Pair()
        val frames = p.seal("x", 5).map { it.copyOf() }
        frames[0][8] = (frames[0][8].toInt() xor 0xFF).toByte()
        val inbox = LabInbox()
        assertThrows(LabCryptoError::class.java) { p.receiveAll(frames, inbox) }
        assertThat(p.receiveAll(p.seal("x", 5), inbox)).isEqualTo(LabInbox.Result.Message("x", 5, 1))
    }

    @Test
    fun `replay window basics`() {
        var w = ReplayWindow()
        assertThat(w.isFresh(0)).isFalse()
        w = w.mark(1).mark(3)
        assertThat(listOf(w.isFresh(1), w.isFresh(2), w.isFresh(3), w.isFresh(4))).containsExactly(false, true, false, true).inOrder()
        w = w.mark(200)
        assertThat(listOf(w.isFresh(136), w.isFresh(137), w.isFresh(200))).containsExactly(false, true, false).inOrder()
        // counters up to UInt32.max
        w = w.mark(0xFFFF_FFFFL)
        assertThat(w.isFresh(0xFFFF_FFFFL)).isFalse()
        assertThat(w.isFresh(0xFFFF_FFFEL)).isTrue()
    }

    @Test
    fun `bad frames`() {
        assertThrows(LabCryptoError.NotAFrame::class.java) { LabFrame(byteArrayOf(1, 2, 3)) }
        assertThrows(LabCryptoError.BadFrame::class.java) { LabFrame(byteArrayOf(0xB1.toByte(), 0, 0, 0, 1, 0)) }
        assertThrows(LabCryptoError.BadFrame::class.java) { LabFrame(byteArrayOf(0xB1.toByte(), 0, 0, 0, 0, 0, 9)) } // counter 0
        assertThrows(LabCryptoError.BadFrame::class.java) { LabFrame(byteArrayOf(0xB1.toByte(), 0, 0, 0, 1, 0x21, 9)) } // index 2 of 2
        val f = LabFrame(byteArrayOf(0xB1.toByte(), 0x80.toByte(), 0, 0, 1, 0x12, 9, 8))
        assertThat(f.counter).isEqualTo(0x8000_0001L)
        assertThat(f.index).isEqualTo(1)
        assertThat(f.count).isEqualTo(3)
        assertThat(f.part.toList()).containsExactly(9.toByte(), 8.toByte()).inOrder()
    }

    @Test
    fun `chunk count mismatch for the same counter is a bad frame`() {
        val p = Pair()
        val long = p.seal("y".repeat(300), 4)
        val inbox = LabInbox()
        inbox.receive(long[0], p.cardA, p.b, p.nodeB)
        val short = p.seal("y", 4)
        assertThrows(LabCryptoError.BadFrame::class.java) { inbox.receive(short[0], p.cardA, p.b, p.nodeB) }
    }

    @Test
    fun `partial messages expire after 15 minutes`() {
        val p = Pair()
        val frames = p.seal("z".repeat(300), 3)
        val inbox = LabInbox()
        inbox.receive(frames[0], p.cardA, p.b, p.nodeB, nowMs = 0)
        // the first part is forgotten; the second alone does not complete the message
        assertThat(inbox.receive(frames[1], p.cardA, p.b, p.nodeB, nowMs = LabInbox.PARTIAL_TIMEOUT_MS))
            .isEqualTo(LabInbox.Result.Incomplete(1, 2))
    }

    @Test
    fun `peer card round trip in a message text`() {
        val p = Pair()
        val body = "🔗 psst: LoRa link\nNode !bd460df0 · key ${LabIdentity.fingerprint(p.a.publicKey)}\n${p.cardA.encoded}\n(psst)"
        assertThat(PeerCard.find(body)).isEqualTo(p.cardA)
        val noMx = PeerCard(1, p.b.publicKey, null, "")
        assertThat(PeerCard.find(noMx.encoded)).isEqualTo(noMx)
        assertThat(PeerCard.find("psstlab1:AAAA")).isNull()
        assertThat(PeerCard.find("no card")).isNull()
        assertThat(PeerCard.find("psstlab1:")).isNull()
        assertThat(p.cardA.encoded.length).isLessThan(140) // fits comfortably into a QR code
        // node 0 is not a node
        assertThat(PeerCard.find(PeerCard(0, p.b.publicKey, null, "x").encoded)).isNull()
        // truncated cards
        val enc = p.cardA.encoded
        for (cut in listOf(10, 50, enc.length - 8)) assertThat(PeerCard.find(enc.substring(0, cut))).isNull()
    }

    @Test
    fun `card name is cut to 60 characters, emoji count as one`() {
        val p = Pair()
        // "e" + combining acute = one character, 3 bytes
        val card = PeerCard(5, p.a.publicKey, null, "e\u0301".repeat(70))
        assertThat(PeerCard.find(card.encoded)!!.name).isEqualTo("e\u0301".repeat(60))
        // then cut to 255 bytes (like iOS, even inside a character): 60 family emoji = 1080 bytes
        val long = PeerCard(5, p.a.publicKey, null, "👨‍👩‍👧".repeat(70))
        assertThat(PeerCard.find(long.encoded)!!.name.toByteArray().size).isAtMost(255 + 3)
    }

    @Test
    fun `fingerprint format`() {
        val f = LabIdentity.fingerprint(ByteArray(32) { 1 })
        assertThat(f.length).isEqualTo(19)
        assertThat(f.split(" ")).hasSize(4)
        assertThat(f).isEqualTo(f.uppercase())
    }

    @Test
    fun `frames needed by text size`() {
        assertThat(LabFormat.framesFor(0)).isEqualTo(1)
        assertThat(LabFormat.framesFor(177)).isEqualTo(1)
        assertThat(LabFormat.framesFor(178)).isEqualTo(2)
        assertThat(LabFormat.framesFor(1535)).isEqualTo(8)
    }
}
