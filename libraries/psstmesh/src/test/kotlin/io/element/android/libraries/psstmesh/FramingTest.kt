/*
 * PSST (D99): Meshtastic stream framing (0x94 0xC3 len) — same cases as the iOS FramingTests.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FramingTest {
    @Test
    fun `round trip with debug text and odd splits`() {
        val a = ByteArray(300) { it.toByte() }
        val b = byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0x01) // contains START bytes itself
        val stream = "INFO boot\n".toByteArray() + StreamFraming.frame(a) + "DEBUG x\n".toByteArray() + StreamFraming.frame(b)
        for (piece in listOf(1, 3, 7, 64, stream.size)) {
            val d = StreamDeframer()
            val got = mutableListOf<ByteArray>()
            var i = 0
            while (i < stream.size) {
                val n = minOf(piece, stream.size - i)
                got += d.feed(stream.copyOfRange(i, i + n))
                i += n
            }
            assertThat(got.map { it.toList() }).containsExactly(a.toList(), b.toList()).inOrder()
            assertThat(d.takeDebugLines()).containsExactly("INFO boot", "DEBUG x").inOrder()
        }
    }

    @Test
    fun `corrupt length resyncs`() {
        val s = byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0x7F, 0xFF.toByte()) + StreamFraming.frame(byteArrayOf(1, 2, 3))
        assertThat(StreamDeframer().feed(s).map { it.toList() }).containsExactly(listOf<Byte>(1, 2, 3))
    }

    @Test
    fun `stray start byte in text`() {
        val s = byteArrayOf(0x41, 0x94.toByte(), 0x42, 0x0A) + StreamFraming.frame(byteArrayOf(7))
        val d = StreamDeframer()
        assertThat(d.feed(s).map { it.toList() }).containsExactly(listOf<Byte>(7))
        assertThat(d.takeDebugLines()).hasSize(1)
    }

    @Test
    fun `empty payload frame`() {
        assertThat(StreamDeframer().feed(StreamFraming.frame(ByteArray(0))).map { it.size }).containsExactly(0)
    }

    @Test
    fun `header layout`() {
        assertThat(StreamFraming.frame(byteArrayOf(9)).toList()).containsExactly(0x94.toByte(), 0xC3.toByte(), 0.toByte(), 1.toByte(), 9.toByte()).inOrder()
        assertThat(StreamFraming.wakeSequence.toList()).isEqualTo(List(32) { 0xC3.toByte() })
    }
}
