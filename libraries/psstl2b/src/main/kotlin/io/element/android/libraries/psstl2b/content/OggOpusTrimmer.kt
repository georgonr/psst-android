/*
 * PSST (R-2612, L2-07): cuts a recorded voice message (Ogg/Opus, as written by the Element X voice recorder) to the
 * selected range without re-encoding — the Opus packets inside the range are re-paged with new granule positions,
 * sequence numbers and CRCs. Precision = one Opus packet (20 ms). The event format of the voice message does not change
 * (the same m.audio + voice flag, duration and waveform computed from the cut).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.content

import java.io.ByteArrayOutputStream

class OggFormatException(message: String) : Exception(message)

object OggOpusTrimmer {
    private const val SAMPLE_RATE = 48_000L
    private const val PACKETS_PER_PAGE = 50

    private val crcTable = IntArray(256) { index ->
        var r = index shl 24
        repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
        r
    }

    fun crc(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) crc = (crc shl 8) xor crcTable[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        return crc
    }

    /** All logical packets of the stream (continued packets joined), in order. */
    fun readPackets(data: ByteArray): Pair<Int, List<ByteArray>> {
        var offset = 0
        var serial = 0
        val packets = mutableListOf<ByteArray>()
        var pending = ByteArrayOutputStream()
        var hasPending = false
        while (offset < data.size) {
            if (offset + 27 > data.size) throw OggFormatException("truncated page header")
            if (data[offset] != 'O'.code.toByte() || data[offset + 1] != 'g'.code.toByte() ||
                data[offset + 2] != 'g'.code.toByte() || data[offset + 3] != 'S'.code.toByte()) {
                throw OggFormatException("missing OggS at $offset")
            }
            serial = readInt(data, offset + 14)
            val segments = data[offset + 26].toInt() and 0xFF
            if (offset + 27 + segments > data.size) throw OggFormatException("truncated segment table")
            var bodyOffset = offset + 27 + segments
            for (s in 0 until segments) {
                val lacing = data[offset + 27 + s].toInt() and 0xFF
                if (bodyOffset + lacing > data.size) throw OggFormatException("truncated page body")
                pending.write(data, bodyOffset, lacing)
                hasPending = true
                bodyOffset += lacing
                if (lacing < 255) {
                    packets += pending.toByteArray()
                    pending = ByteArrayOutputStream()
                    hasPending = false
                }
            }
            offset = bodyOffset
        }
        if (hasPending && pending.size() > 0) packets += pending.toByteArray()
        return serial to packets
    }

    /** Samples (48 kHz) of one Opus packet, from its TOC byte (RFC 6716 §3.1). */
    fun packetSamples(packet: ByteArray): Int {
        if (packet.isEmpty()) return 0
        val toc = packet[0].toInt() and 0xFF
        val config = toc shr 3
        val frameSamples = when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
            config < 16 -> intArrayOf(480, 960)[config and 1]
            else -> intArrayOf(120, 240, 480, 960)[config and 3]
        }
        val frames = when (toc and 3) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 0
        }
        return frameSamples * frames
    }

    /** Pre-skip of an OpusHead packet (bytes 10-11, little endian). */
    fun preSkip(head: ByteArray): Int {
        if (head.size < 19 || String(head, 0, 8, Charsets.US_ASCII) != "OpusHead") throw OggFormatException("no OpusHead")
        return (head[10].toInt() and 0xFF) or ((head[11].toInt() and 0xFF) shl 8)
    }

    data class Result(val data: ByteArray, val durationMs: Long)

    /** Total duration (ms) of an Ogg/Opus file's audio. */
    fun durationMs(data: ByteArray): Long {
        val (_, packets) = readPackets(data)
        if (packets.size < 2) return 0
        val samples = packets.drop(2).sumOf { packetSamples(it).toLong() } - preSkip(packets[0])
        return maxOf(0, samples) * 1000 / SAMPLE_RATE
    }

    /** Keeps the packets whose middle lies in [startMs, endMs). */
    fun trim(data: ByteArray, startMs: Long, endMs: Long): Result {
        val (serial, packets) = readPackets(data)
        if (packets.size < 2) throw OggFormatException("no Opus headers")
        val head = packets[0]
        val tags = packets[1]
        val skip = preSkip(head)
        val startSamples = startMs * SAMPLE_RATE / 1000
        val endSamples = endMs * SAMPLE_RATE / 1000
        var position = -skip.toLong()
        val kept = mutableListOf<ByteArray>()
        for (packet in packets.drop(2)) {
            val samples = packetSamples(packet)
            val middle = position + samples / 2
            if (middle >= startSamples && middle < endSamples) kept += packet
            position += samples
        }
        if (kept.isEmpty()) throw OggFormatException("empty range")
        val out = ByteArrayOutputStream()
        var sequence = 0
        writePage(out, headerType = 0x02, granule = 0, serial = serial, sequence = sequence++, packets = listOf(head))
        writePage(out, headerType = 0x00, granule = 0, serial = serial, sequence = sequence++, packets = listOf(tags))
        var granule = skip.toLong()
        val pages = kept.chunked(PACKETS_PER_PAGE)
        pages.forEachIndexed { index, chunk ->
            granule += chunk.sumOf { packetSamples(it).toLong() }
            val type = if (index == pages.lastIndex) 0x04 else 0x00
            writePage(out, headerType = type, granule = granule, serial = serial, sequence = sequence++, packets = chunk)
        }
        val keptSamples = kept.sumOf { packetSamples(it).toLong() }
        return Result(out.toByteArray(), keptSamples * 1000 / SAMPLE_RATE)
    }

    /** Writes one page (packets may not exceed 255 segments in total; Opus voice packets are small). */
    fun writePage(out: ByteArrayOutputStream, headerType: Int, granule: Long, serial: Int, sequence: Int, packets: List<ByteArray>) {
        val lacing = ByteArrayOutputStream()
        val body = ByteArrayOutputStream()
        for (packet in packets) {
            var remaining = packet.size
            while (remaining >= 255) {
                lacing.write(255)
                remaining -= 255
            }
            lacing.write(remaining)
            body.write(packet)
        }
        val segments = lacing.toByteArray()
        if (segments.size > 255) {
            // Split into several pages (only for very large packets, e.g. long OpusTags).
            val half = packets.size / 2
            if (half == 0) throw OggFormatException("packet too large for one page")
            writePage(out, headerType and 0x02, -1, serial, sequence, packets.subList(0, half))
            writePage(out, headerType and 0x04.inv(), granule, serial, sequence, packets.subList(half, packets.size))
            return
        }
        val header = ByteArray(27 + segments.size)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(header)
        header[4] = 0
        header[5] = headerType.toByte()
        writeLong(header, 6, granule)
        writeInt(header, 14, serial)
        writeInt(header, 18, sequence)
        writeInt(header, 22, 0)
        header[26] = segments.size.toByte()
        segments.copyInto(header, 27)
        val page = header + body.toByteArray()
        writeInt(page, 22, crc(page))
        out.write(page)
    }

    private fun readInt(data: ByteArray, at: Int): Int =
        (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8) or ((data[at + 2].toInt() and 0xFF) shl 16) or ((data[at + 3].toInt() and 0xFF) shl 24)

    private fun writeInt(data: ByteArray, at: Int, value: Int) {
        for (i in 0 until 4) data[at + i] = (value ushr (8 * i)).toByte()
    }

    private fun writeLong(data: ByteArray, at: Int, value: Long) {
        for (i in 0 until 8) data[at + i] = (value ushr (8 * i)).toByte()
    }
}
