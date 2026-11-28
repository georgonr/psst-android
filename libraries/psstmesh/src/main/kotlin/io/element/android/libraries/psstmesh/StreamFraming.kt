/*
 * PSST (D99): Meshtastic streaming protocol (serial / TCP) — https://meshtastic.org/docs/development/device/client-api/
 * Every protobuf is preceded by a 4-byte header: START1 0x94, START2 0xC3, length MSB, length LSB.
 * Anything between frames is device debug output (log text). A length > 512 is treated as corrupt: resync on START1.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import java.io.ByteArrayOutputStream

object StreamFraming {
    const val START1: Byte = 0x94.toByte()
    const val START2: Byte = 0xC3.toByte()
    const val MAX_PACKET = 512

    /** Header + protobuf bytes, ready to write to the serial port. */
    fun frame(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PACKET) { "ToRadio larger than 512 bytes" }
        return byteArrayOf(START1, START2, (payload.size shr 8).toByte(), (payload.size and 0xFF).toByte()) + payload
    }

    /** Bytes the official clients send first so a sleeping device wakes up and resyncs its parser (32 × START2). */
    val wakeSequence: ByteArray get() = ByteArray(32) { START2 }
}

/** Incremental parser: feed arbitrary chunks of the byte stream, get complete FromRadio protobufs and the debug text. */
class StreamDeframer {
    private var buffer = ByteArray(0)
    private val debugText = ByteArrayOutputStream()

    /** Returns complete payloads found so far (in order). Partial data is kept for the next call. */
    fun feed(bytes: ByteArray): List<ByteArray> {
        buffer += bytes
        val frames = mutableListOf<ByteArray>()
        while (true) {
            val start = buffer.indexOf(StreamFraming.START1)
            if (start < 0) {
                debugText.write(buffer)
                buffer = ByteArray(0)
                break
            }
            if (start > 0) {
                debugText.write(buffer, 0, start)
                buffer = buffer.copyOfRange(start, buffer.size)
            }
            // buffer now starts with START1
            if (buffer.size < 2) break
            if (buffer[1] != StreamFraming.START2) {
                // not a header — the 0x94 was text; skip it and look for the next START1
                debugText.write(buffer[0].toInt())
                buffer = buffer.copyOfRange(1, buffer.size)
                continue
            }
            if (buffer.size < 4) break
            val length = ((buffer[2].toInt() and 0xFF) shl 8) or (buffer[3].toInt() and 0xFF)
            if (length > StreamFraming.MAX_PACKET) {
                buffer = buffer.copyOfRange(1, buffer.size) // corrupt: resync on the next START1
                continue
            }
            if (buffer.size < 4 + length) break
            frames += buffer.copyOfRange(4, 4 + length)
            buffer = buffer.copyOfRange(4 + length, buffer.size)
        }
        return frames
    }

    /** Takes the accumulated device debug text (complete lines) — for logging only. */
    fun takeDebugLines(): List<String> {
        val all = debugText.toByteArray()
        val lastNewline = all.lastIndexOf(0x0A.toByte())
        if (lastNewline < 0) return emptyList()
        debugText.reset()
        debugText.write(all, lastNewline + 1, all.size - lastNewline - 1)
        return String(all, 0, lastNewline + 1, Charsets.UTF_8).split('\n', '\r').filter { it.isNotEmpty() }
    }
}
