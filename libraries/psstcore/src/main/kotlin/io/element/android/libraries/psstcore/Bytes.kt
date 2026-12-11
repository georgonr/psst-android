/*
 * PSST (LORA-CORE): little-endian helpers, hex, UTF-8 truncation. All multi-byte integers of the companion protocol
 * are little-endian; strings are UTF-8, fixed fields are NUL padded.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import java.io.ByteArrayOutputStream

object Hex {
    private const val DIGITS = "0123456789abcdef"

    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(DIGITS[v ushr 4]).append(DIGITS[v and 0x0F])
        }
        return sb.toString()
    }

    /** Null when [s] is not an even-length hex string (either case). */
    fun decodeOrNull(s: String): ByteArray? {
        if (s.length % 2 != 0) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(s[2 * i], 16)
            val lo = Character.digit(s[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun decode(s: String): ByteArray = requireNotNull(decodeOrNull(s)) { "not hex" }

    fun isLowerHex(s: String, length: Int): Boolean = s.length == length && s.all { it in '0'..'9' || it in 'a'..'f' }
}

object Utf8 {
    /** [s] cut to at most [maxBytes] UTF-8 bytes without splitting a code point. */
    fun truncate(s: String, maxBytes: Int): String {
        if (s.toByteArray(Charsets.UTF_8).size <= maxBytes) return s
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (used + n > maxBytes) break
            sb.appendCodePoint(cp)
            used += n
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    fun byteLength(s: String): Int = s.toByteArray(Charsets.UTF_8).size
}

internal class FrameWriter(code: Int) {
    private val out = ByteArrayOutputStream()

    init {
        u8(code)
    }

    fun u8(v: Int) = apply { out.write(v and 0xFF) }

    fun u32(v: Long) = apply {
        out.write((v and 0xFF).toInt())
        out.write(((v ushr 8) and 0xFF).toInt())
        out.write(((v ushr 16) and 0xFF).toInt())
        out.write(((v ushr 24) and 0xFF).toInt())
    }

    fun bytes(b: ByteArray) = apply { out.write(b) }

    fun zeros(n: Int) = apply { repeat(n) { out.write(0) } }

    /** [s] as UTF-8 in a field of [size] bytes, cut to size - 1 bytes so it stays NUL terminated. */
    fun fixedString(s: String, size: Int) = apply {
        val b = Utf8.truncate(s, size - 1).toByteArray(Charsets.UTF_8)
        out.write(b)
        zeros(size - b.size)
    }

    fun build(): ByteArray = out.toByteArray()
}

internal class FrameReader(private val b: ByteArray, private var pos: Int = 0) {
    val remaining: Int get() = b.size - pos
    val position: Int get() = pos

    fun u8(): Int = b[pos++].toInt() and 0xFF

    fun i8(): Int = b[pos++].toInt()

    fun u16(): Int {
        val v = (b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    fun u32(): Long {
        var v = 0L
        for (i in 0 until 4) v = v or ((b[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 4
        return v
    }

    fun i32(): Int = u32().toInt()

    fun bytes(n: Int): ByteArray {
        val r = b.copyOfRange(pos, pos + n)
        pos += n
        return r
    }

    fun skip(n: Int) {
        pos += n
    }

    /** A NUL-padded field of [size] bytes. */
    fun fixedString(size: Int): String {
        val raw = bytes(size)
        val end = raw.indexOf(0).let { if (it < 0) raw.size else it }
        return String(raw, 0, end, Charsets.UTF_8)
    }

    /** Everything that is left, up to the first NUL. */
    fun restString(): String {
        val raw = bytes(remaining)
        val end = raw.indexOf(0).let { if (it < 0) raw.size else it }
        return String(raw, 0, end, Charsets.UTF_8)
    }
}
