/*
 * PSST (D99): BLE read/write cycle (BleSession) with a fake link, and the scan list (first-seen order, throttled) with
 * a simulated scanner — same cases as the iOS BLESessionTests / ScanListTests.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

class FakeLink : BleLink {
    var reads = 0
    var subscribed = false
    val writes = mutableListOf<List<Byte>>()
    override fun readFromRadio() {
        reads++
    }

    override fun writeToRadio(data: ByteArray) {
        writes += data.toList()
    }

    override fun subscribeFromNum() {
        subscribed = true
    }
}

class BleSessionTest {
    @Test
    fun `drains until empty`() {
        val s = BleSession()
        val l = FakeLink()
        s.link = l
        val got = mutableListOf<List<Byte>>()
        s.onFromRadio = { got += it.toList() }
        s.drain()
        assertThat(l.reads).isEqualTo(0) // not ready yet: nothing happens before the characteristics are found
        s.linkReady()
        assertThat(l.subscribed).isTrue()
        assertThat(l.reads).isEqualTo(1)
        s.didRead(byteArrayOf(1), null)
        s.didRead(byteArrayOf(2), null)
        assertThat(l.reads).isEqualTo(3)
        s.didRead(ByteArray(0), null) // empty → stop
        assertThat(l.reads).isEqualTo(3)
        assertThat(got).containsExactly(listOf<Byte>(1), listOf<Byte>(2)).inOrder()
        s.didNotifyFromNum()
        assertThat(l.reads).isEqualTo(4)
    }

    @Test
    fun `notify during a read reads again`() {
        val s = BleSession()
        val l = FakeLink()
        s.link = l
        s.linkReady()
        s.didNotifyFromNum() // read in flight → only remembered
        assertThat(l.reads).isEqualTo(1)
        s.didRead(ByteArray(0), null)
        assertThat(l.reads).isEqualTo(2)
    }

    @Test
    fun `read error stops the cycle until the next trigger`() {
        val s = BleSession()
        val l = FakeLink()
        s.link = l
        s.linkReady()
        s.didRead(null, IllegalStateException("insufficient authentication"))
        assertThat(l.reads).isEqualTo(1)
        assertThat(s.reading).isFalse()
        s.drain() // the transport retries after a delay
        assertThat(l.reads).isEqualTo(2)
    }

    @Test
    fun `writes are serialized and followed by a read`() {
        val s = BleSession()
        val l = FakeLink()
        s.link = l
        s.send(byteArrayOf(1)) // before the link is ready: queued
        assertThat(l.writes).isEmpty()
        s.linkReady()
        assertThat(l.writes).containsExactly(listOf<Byte>(1))
        assertThat(l.reads).isEqualTo(1)
        s.send(byteArrayOf(2))
        assertThat(l.writes).hasSize(1) // one write-with-response at a time
        s.didWrite(null)
        assertThat(l.writes).containsExactly(listOf<Byte>(1), listOf<Byte>(2)).inOrder()
        s.didRead(ByteArray(0), null) // the read in flight finishes empty → read again (write happened meanwhile)
        assertThat(l.reads).isEqualTo(2)
        s.didWrite(null)
        s.reset()
        s.send(byteArrayOf(3))
        assertThat(l.writes).hasSize(2) // after a disconnect nothing is written until the link is ready again
    }

    @Test
    fun `uuids match the official API`() {
        assertThat(MeshtasticBle.SERVICE).isEqualTo("6ba1b218-15a8-461f-9fa8-5dcae273eafd")
        assertThat(MeshtasticBle.TO_RADIO).isEqualTo("f75c76d2-129e-4dad-a1dd-7866124401e7")
        assertThat(MeshtasticBle.FROM_RADIO).isEqualTo("2c55e69e-4993-11ed-b878-0242ac120002")
        assertThat(MeshtasticBle.FROM_NUM).isEqualTo("ed9da18c-a800-4f66-a670-aa7547e34453")
        for (u in listOf(MeshtasticBle.SERVICE, MeshtasticBle.TO_RADIO, MeshtasticBle.FROM_RADIO, MeshtasticBle.FROM_NUM)) {
            assertThat(UUID.fromString(u).toString()).isEqualTo(u)
        }
    }
}

class ScanListTest {
    /** Regression test of iOS L1c ("the LoRa screen closes while scanning"), simulated scanner. */
    @Test
    fun `simulated scanner keeps rows stable and throttles updates`() {
        val list = ScanList(intervalMs = 500)
        var publishes = 0
        val ids = (0 until 4).map { "AA:BB:CC:DD:EE:0$it" }
        val start = 1_000_000L
        val orders = mutableListOf<List<String>>()
        val rnd = Random(1)
        // 3 s of advertising: a new radio every 0.5 s, each radio re-advertises every 50 ms with ±10 dB jitter
        for (tick in 0 until 60) {
            val now = start + tick * 50L
            val visible = minOf(ids.size, tick / 10 + 1)
            for (i in 0 until visible) {
                if (list.ingest(ids[i], "Meshtastic_$i", -60 - rnd.nextInt(0, 11) - i, now)) publishes++
            }
            if (list.flush(now)) publishes++
            orders += list.published.map { it.id }
        }
        if (list.flush(start + 10_000)) publishes++
        assertThat(list.published.map { it.id }.toSet()).isEqualTo(ids.toSet())
        // already visible rows never change their position
        for ((a, b) in orders.zipWithNext()) {
            assertThat(b.take(a.size)).isEqualTo(a)
        }
        // ≤ 2 updates per second of simulated time (+ the final flush), not one per advertisement (~150)
        assertThat(publishes).isAtMost(8)
        assertThat(publishes).isAtLeast(4)
    }

    @Test
    fun `pending update is reported with its delay`() {
        val list = ScanList(intervalMs = 500)
        assertThat(list.ingest("a", "A", -50, 0)).isTrue()
        assertThat(list.ingest("b", "B", -50, 100)).isFalse()
        assertThat(list.nextFlushDelay(100)).isEqualTo(400)
        assertThat(list.flush(499)).isFalse()
        assertThat(list.flush(500)).isTrue()
        assertThat(list.published.map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(list.nextFlushDelay(600)).isNull()
    }
}
