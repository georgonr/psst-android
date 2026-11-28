/*
 * PSST (D99): psst end-to-end encryption of LoRa direct messages (on top of whatever Meshtastic does).
 * Byte-for-byte the format of the iOS implementation (PsstMesh/LabCrypto.swift); both check
 * src/test/resources/psst-lora-vectors-v1.json.
 *
 * Keys     every psst user with LoRa has a static X25519 key pair. Peers learn each other's public key and LoRa node
 *          number from a PeerCard sent in an end-to-end encrypted psst (Matrix) chat or scanned as a QR code.
 * Key      per direction: K(A→B) = HKDF-SHA256(X25519(a, B), salt "psst-lab/lora/v1",
 *          info "psst-lab/lora/v1 msg" ‖ pubA ‖ pubB ‖ nodeA ‖ nodeB), 32 bytes. Separate keys per direction, so the two
 *          sides never use the same (key, nonce) pair even with equal counters.
 * Cipher   ChaCha20-Poly1305. Nonce = 8 zero bytes ‖ counter (UInt32 BE). The counter is per (sender, peer),
 *          strictly increasing and persisted BEFORE sending → a nonce is never reused with the same key.
 * AAD      the 6-byte header without the chunk index (magic, counter, chunk count) ‖ sender node ‖ recipient node.
 * Frame    [0] 0xB1 magic/version  [1..4] counter BE  [5] chunk index << 4 | (chunk count − 1)  [6...] ciphertext part.
 *          The sealed box (ciphertext ‖ 16-byte tag) of the whole message is split into ≤ 16 parts; the receiver puts the
 *          parts together by (sender node, counter) and opens the box only when all parts are there.
 * Plain    [0] content type (0x01 = UTF-8 text)  [1...] UTF-8 text.
 * Replay   the receiver keeps, per peer, the highest counter + a 64-message sliding window; a counter seen before or
 *          older than the window is rejected. Only a message whose tag verifies is marked as seen.
 *
 * Library: BouncyCastle lightweight API (X25519 from RFC 7748, HKDFBytesGenerator, ChaCha20Poly1305 with an explicit
 * nonce). It runs unchanged on the JVM (unit tests, serial tool) and on every Android version from minSdk 24, where the
 * platform has neither X25519 (API 33+ only via KeyAgreement "XDH") nor ChaCha20-Poly1305 with a caller-chosen nonce.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.BreakIterator
import java.util.Base64

sealed class LabCryptoError(message: String) : Exception(message) {
    data object NotAFrame : LabCryptoError("not a psst LoRa frame") {
        private fun readResolve(): Any = NotAFrame
    }

    data object BadFrame : LabCryptoError("malformed psst LoRa frame") {
        private fun readResolve(): Any = BadFrame
    }

    data class MessageTooLong(val maxBytes: Int) : LabCryptoError("message too long (max $maxBytes bytes)")
    data object AuthenticationFailed : LabCryptoError("authentication failed") {
        private fun readResolve(): Any = AuthenticationFailed
    }

    data class Replayed(val counter: Long) : LabCryptoError("replayed counter $counter")
    data object UnknownContentType : LabCryptoError("unknown content type") {
        private fun readResolve(): Any = UnknownContentType
    }

    data object InvalidKey : LabCryptoError("invalid X25519 key") {
        private fun readResolve(): Any = InvalidKey
    }
}

object LabFormat {
    const val MAGIC: Byte = 0xB1.toByte()
    const val HEADER_LENGTH = 6
    const val TAG_LENGTH = 16
    const val MAX_CHUNKS = 16

    /** Bytes of one frame (header + part); stays below the 255-byte LoRa frame with the Meshtastic overhead. */
    const val MAX_FRAME_BYTES = 200
    const val MAX_PART_BYTES = MAX_FRAME_BYTES - HEADER_LENGTH

    /** Max frames of one encrypted message the app allows (8 frames, ~8 × 1–2 s of airtime on LongFast). */
    const val APP_MAX_CHUNKS = 8

    /** Content type of the plaintext: UTF-8 text. */
    const val CONTENT_TEXT: Byte = 0x01

    fun maxTextBytes(chunks: Int = APP_MAX_CHUNKS): Int = chunks * MAX_PART_BYTES - TAG_LENGTH - 1

    /** Number of frames a text of [utf8Bytes] bytes needs. */
    fun framesFor(utf8Bytes: Int): Int = maxOf(1, ceilDiv(utf8Bytes + 1 + TAG_LENGTH, MAX_PART_BYTES))

    internal val SALT = "psst-lab/lora/v1".toByteArray(Charsets.UTF_8)
    internal val INFO = "psst-lab/lora/v1 msg".toByteArray(Charsets.UTF_8)

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b
}

// MARK: - Identity

/** Static X25519 key pair of this phone. [rawPrivateKey] is the raw 32-byte scalar (clamped by the X25519 function). */
class LabIdentity(rawPrivateKey: ByteArray) {
    private val privateKey: ByteArray = rawPrivateKey.copyOf()
    val publicKey: ByteArray

    init {
        if (rawPrivateKey.size != X25519.SCALAR_SIZE) throw LabCryptoError.InvalidKey
        publicKey = ByteArray(X25519.POINT_SIZE).also { X25519.generatePublicKey(privateKey, 0, it, 0) }
    }

    val rawPrivateKey: ByteArray get() = privateKey.copyOf()

    internal fun sharedSecret(peerPublicKey: ByteArray): ByteArray {
        if (peerPublicKey.size != X25519.POINT_SIZE) throw LabCryptoError.InvalidKey
        val out = ByteArray(X25519.POINT_SIZE)
        // false = all-zero result (low-order point): refuse, like CryptoKit
        if (!X25519.calculateAgreement(privateKey, 0, peerPublicKey, 0, out, 0)) throw LabCryptoError.InvalidKey
        return out
    }

    companion object {
        fun generate(random: SecureRandom = SecureRandom()): LabIdentity {
            val k = ByteArray(X25519.SCALAR_SIZE)
            X25519.generatePrivateKey(random, k)
            return LabIdentity(k)
        }

        /** Short human-comparable fingerprint of a public key: first 8 bytes of SHA-256, hex in 4 groups. */
        fun fingerprint(publicKey: ByteArray): String {
            val hex = MessageDigest.getInstance("SHA-256").digest(publicKey).copyOf(8).toHex().uppercase()
            return hex.chunked(4).joinToString(" ")
        }
    }
}

// MARK: - Peer card (key + "Matrix user ↔ LoRa node" binding)

/**
 * What two psst users exchange: public key, LoRa node and (optionally) the Matrix user ID.
 * Text form `psstlab1:<base64url>` — used both in the Matrix message and in the QR code.
 */
class PeerCard(
    val nodeNum: Long,
    publicKey: ByteArray,
    val matrixUserId: String?,
    val name: String,
) {
    private val key = publicKey.copyOf()
    val publicKey: ByteArray get() = key.copyOf()

    val encoded: String
        get() {
            val d = ByteArrayOutputStream()
            d.write(1)
            d.write(nodeNum.toBE32())
            d.write(key)
            val mx = (matrixUserId ?: "").toByteArray(Charsets.UTF_8).take(255).toByteArray()
            d.write(mx.size)
            d.write(mx)
            val nm = graphemePrefix(name, 60).toByteArray(Charsets.UTF_8).take(255).toByteArray()
            d.write(nm.size)
            d.write(nm)
            return PREFIX + d.toByteArray().base64Url()
        }

    fun copy(nodeNum: Long = this.nodeNum, matrixUserId: String? = this.matrixUserId, name: String = this.name) =
        PeerCard(nodeNum, key, matrixUserId, name)

    override fun equals(other: Any?): Boolean = other is PeerCard &&
        other.nodeNum == nodeNum && other.key.contentEquals(key) && other.matrixUserId == matrixUserId && other.name == name

    override fun hashCode(): Int = ((nodeNum.hashCode() * 31 + key.contentHashCode()) * 31 + (matrixUserId?.hashCode() ?: 0)) * 31 + name.hashCode()

    override fun toString(): String = "PeerCard(${MeshNode.userId(nodeNum)}, ${LabIdentity.fingerprint(key)}, $matrixUserId, $name)"

    companion object {
        const val PREFIX = "psstlab1:"

        /** Finds and parses the first `psstlab1:` token in a text (a Matrix message body or a scanned QR code). */
        fun find(text: String): PeerCard? {
            val start = text.indexOf(PREFIX)
            if (start < 0) return null
            val token = StringBuilder()
            var i = start + PREFIX.length
            while (i < text.length) {
                val cp = text.codePointAt(i)
                if (!isTokenCodePoint(cp)) break
                token.appendCodePoint(cp)
                i += Character.charCount(cp)
            }
            val d = base64UrlDecode(token.toString()) ?: return null
            if (d.size < 1 + 4 + 32 + 2 || d[0] != 1.toByte()) return null
            var p = 1
            val node = d.readBE32(p)
            p += 4
            val pub = d.copyOfRange(p, p + 32)
            p += 32
            if (p >= d.size) return null
            val mxLen = d[p].toInt() and 0xFF
            p += 1
            if (p + mxLen >= d.size) return null
            val mx = String(d, p, mxLen, Charsets.UTF_8)
            p += mxLen
            val nmLen = d[p].toInt() and 0xFF
            p += 1
            if (p + nmLen > d.size) return null
            val nm = String(d, p, nmLen, Charsets.UTF_8)
            if (node == 0L) return null
            return PeerCard(node, pub, mx.ifEmpty { null }, nm)
        }

        // Same token rule as the iOS side (Character.isLetter || isNumber || "-" || "_").
        private fun isTokenCodePoint(cp: Int): Boolean {
            if (cp == '-'.code || cp == '_'.code) return true
            if (Character.isLetter(cp)) return true
            return when (Character.getType(cp).toByte()) {
                Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
                else -> false
            }
        }
    }
}

// MARK: - Replay window

@Serializable
data class ReplayWindow(
    val highest: Long = 0,
    /** bit i = counter (highest − i) seen */
    val bitmap: Long = 0,
) {
    fun isFresh(c: Long): Boolean {
        if (c == 0L) return false // counters start at 1
        if (c > highest) return true
        val diff = highest - c
        if (diff >= SIZE) return false
        return bitmap and (1L shl diff.toInt()) == 0L
    }

    fun mark(c: Long): ReplayWindow = if (c > highest) {
        val shift = c - highest
        val shifted = if (shift >= SIZE) 0L else bitmap shl shift.toInt()
        ReplayWindow(highest = c, bitmap = shifted or 1L)
    } else {
        val diff = highest - c
        if (diff >= SIZE) this else copy(bitmap = bitmap or (1L shl diff.toInt()))
    }

    companion object {
        const val SIZE = 64L
    }
}

// MARK: - Seal / open

object LabCrypto {
    fun directionKey(
        identity: LabIdentity,
        senderPub: ByteArray,
        senderNode: Long,
        recipientPub: ByteArray,
        recipientNode: Long,
        peerPub: ByteArray,
    ): ByteArray {
        val shared = identity.sharedSecret(peerPub)
        val info = LabFormat.INFO + senderPub + recipientPub + senderNode.toBE32() + recipientNode.toBE32()
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(shared, LabFormat.SALT, info))
        return ByteArray(32).also { hkdf.generateBytes(it, 0, 32) }
    }

    internal fun nonce(counter: Long): ByteArray = ByteArray(8) + counter.toBE32()

    internal fun aad(counter: Long, chunks: Int, senderNode: Long, recipientNode: Long): ByteArray =
        byteArrayOf(LabFormat.MAGIC) + counter.toBE32() + byteArrayOf((chunks - 1).toByte()) + senderNode.toBE32() + recipientNode.toBE32()

    /** Encrypts [text] for the peer and returns the LoRa frames (each ≤ [LabFormat.MAX_FRAME_BYTES]). */
    fun seal(
        text: String,
        counter: Long,
        identity: LabIdentity,
        myNode: Long,
        peer: PeerCard,
        maxChunks: Int = LabFormat.APP_MAX_CHUNKS,
    ): List<ByteArray> {
        require(counter in 1..0xFFFF_FFFFL)
        val plain = byteArrayOf(LabFormat.CONTENT_TEXT) + text.toByteArray(Charsets.UTF_8)
        val chunks = LabFormat.framesFor(plain.size - 1)
        val allowed = minOf(maxChunks, LabFormat.MAX_CHUNKS)
        if (chunks > allowed) throw LabCryptoError.MessageTooLong(LabFormat.maxTextBytes(allowed))
        val key = directionKey(
            identity = identity,
            senderPub = identity.publicKey,
            senderNode = myNode,
            recipientPub = peer.publicKey,
            recipientNode = peer.nodeNum,
            peerPub = peer.publicKey,
        )
        val body = aead(true, key, nonce(counter), aad(counter, chunks, myNode, peer.nodeNum), plain)
        return (0 until chunks).map { i ->
            val lo = i * LabFormat.MAX_PART_BYTES
            val hi = minOf(lo + LabFormat.MAX_PART_BYTES, body.size)
            byteArrayOf(LabFormat.MAGIC) + counter.toBE32() + byteArrayOf(((i shl 4) or (chunks - 1)).toByte()) + body.copyOfRange(lo, hi)
        }
    }

    /** Opens a complete message (all parts, in order). Replay check is the caller's job (see [LabInbox]). */
    fun open(body: ByteArray, counter: Long, chunks: Int, identity: LabIdentity, myNode: Long, peer: PeerCard): String {
        if (body.size <= LabFormat.TAG_LENGTH) throw LabCryptoError.BadFrame
        val key = directionKey(
            identity = identity,
            senderPub = peer.publicKey,
            senderNode = peer.nodeNum,
            recipientPub = identity.publicKey,
            recipientNode = myNode,
            peerPub = peer.publicKey,
        )
        val plain = try {
            aead(false, key, nonce(counter), aad(counter, chunks, peer.nodeNum, myNode), body)
        } catch (e: InvalidCipherTextException) {
            throw LabCryptoError.AuthenticationFailed
        }
        if (plain.isEmpty() || plain[0] != LabFormat.CONTENT_TEXT) throw LabCryptoError.UnknownContentType
        return String(plain, 1, plain.size - 1, Charsets.UTF_8)
    }

    private fun aead(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), LabFormat.TAG_LENGTH * 8, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(input.size))
        var n = cipher.processBytes(input, 0, input.size, out, 0)
        n += cipher.doFinal(out, n)
        return if (n == out.size) out else out.copyOf(n)
    }
}

// MARK: - Frame header

class LabFrame(d: ByteArray) {
    val counter: Long
    val index: Int
    val count: Int
    val part: ByteArray

    init {
        if (d.isEmpty() || d[0] != LabFormat.MAGIC) throw LabCryptoError.NotAFrame
        if (d.size <= LabFormat.HEADER_LENGTH) throw LabCryptoError.BadFrame
        counter = d.readBE32(1)
        val b = d[5].toInt() and 0xFF
        index = b shr 4
        count = (b and 0x0F) + 1
        part = d.copyOfRange(LabFormat.HEADER_LENGTH, d.size)
        if (index >= count || counter <= 0) throw LabCryptoError.BadFrame
    }

    companion object {
        fun isLabFrame(d: ByteArray): Boolean = d.isNotEmpty() && d[0] == LabFormat.MAGIC
    }
}

// MARK: - Reassembly + replay protection

/** Collects frames from peers, opens complete messages, enforces the replay window. Not thread-safe. */
class LabInbox(windows: Map<Long, ReplayWindow> = emptyMap()) {
    private data class Key(val node: Long, val counter: Long)
    private class Partial(val count: Int, val parts: MutableMap<Int, ByteArray>, val firstSeen: Long)

    private val partials = HashMap<Key, Partial>()
    private val _windows = HashMap(windows)

    /** Replay windows per peer node (persist them). */
    val windows: Map<Long, ReplayWindow> get() = HashMap(_windows)

    fun resetWindow(node: Long) {
        _windows.remove(node)
    }

    sealed interface Result {
        data class Incomplete(val received: Int, val of: Int) : Result
        data class Message(val text: String, val counter: Long, val chunks: Int) : Result
        data object DuplicateFrame : Result
    }

    fun receive(frame: ByteArray, from: PeerCard, identity: LabIdentity, myNode: Long, nowMs: Long = System.currentTimeMillis()): Result {
        val f = LabFrame(frame)
        val w = _windows[from.nodeNum] ?: ReplayWindow()
        if (!w.isFresh(f.counter)) throw LabCryptoError.Replayed(f.counter)
        partials.entries.removeAll { nowMs - it.value.firstSeen >= PARTIAL_TIMEOUT_MS }
        val k = Key(from.nodeNum, f.counter)
        val p = partials[k] ?: Partial(f.count, HashMap(), nowMs)
        if (p.count != f.count) throw LabCryptoError.BadFrame
        if (p.parts.containsKey(f.index)) return Result.DuplicateFrame
        p.parts[f.index] = f.part
        if (p.parts.size != p.count) {
            partials[k] = p
            return Result.Incomplete(received = p.parts.size, of = p.count)
        }
        partials.remove(k)
        val body = ByteArrayOutputStream().apply { for (i in 0 until p.count) write(p.parts.getValue(i)) }.toByteArray()
        val text = LabCrypto.open(body, f.counter, p.count, identity, myNode, from)
        _windows[from.nodeNum] = w.mark(f.counter)
        return Result.Message(text = text, counter = f.counter, chunks = p.count)
    }

    companion object {
        const val PARTIAL_TIMEOUT_MS = 15 * 60 * 1000L
    }
}

// MARK: - Helpers

internal fun Long.toBE32(): ByteArray = byteArrayOf((this shr 24).toByte(), (this shr 16).toByte(), (this shr 8).toByte(), this.toByte())

internal fun ByteArray.readBE32(i: Int): Long =
    ((this[i].toLong() and 0xFF) shl 24) or ((this[i + 1].toLong() and 0xFF) shl 16) or
        ((this[i + 2].toLong() and 0xFF) shl 8) or (this[i + 3].toLong() and 0xFF)

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

internal fun ByteArray.base64Url(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)

/** Same as Foundation's `Data(base64Encoded:)` after the URL-safe alphabet is mapped and padding added. */
internal fun base64UrlDecode(s: String): ByteArray? {
    var b = s.replace('-', '+').replace('_', '/')
    while (b.length % 4 != 0) b += "="
    return try {
        Base64.getDecoder().decode(b)
    } catch (e: IllegalArgumentException) {
        null
    }
}

/** First [max] user-perceived characters (grapheme clusters), like Swift's `String.prefix`. */
internal fun graphemePrefix(s: String, max: Int): String {
    val it = BreakIterator.getCharacterInstance()
    it.setText(s)
    var end = 0
    var n = 0
    while (n < max) {
        val next = it.next()
        if (next == BreakIterator.DONE) return s
        end = next
        n++
    }
    return s.substring(0, end)
}
