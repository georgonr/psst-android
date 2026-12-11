/*
 * PSST (LORA-CORE): the client against a scripted radio — connect sequence order, one request in flight, timeouts,
 * drain on MSG_WAITING, send + SEND_CONFIRMED, delivery deadlines.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClientTest {
    private val pk = ByteArray(32) { (0xA0 + it).toByte() }
    private val other = ByteArray(32) { (0xB0 + it).toByte() }

    private fun hex(s: String) = Hex.decode(s.replace(" ", ""))

    /** A radio that answers like MyMesh.cpp; [queue] = messages waiting in its offline queue. */
    private inner class FakeRadio(val scope: CoroutineScope) {
        val written = mutableListOf<Int>()
        val queue = ArrayDeque<ByteArray>()
        var channels = 3
        var silent = false
        lateinit var client: PsstCoreClient

        fun reply(vararg frames: ByteArray) = frames.forEach { f -> scope.launch { client.onFrame(f) } }

        suspend fun write(frame: ByteArray): Boolean {
            val code = frame[0].toInt() and 0xFF
            written += code
            if (silent) return true
            when (code) {
                Cmd.APP_START -> reply(
                    hex("05 01 16 1e") + pk + ByteArray(12) + hex("f2 44 0d 00 24 f4 00 00 07 05") + "Node".toByteArray()
                )
                Cmd.DEVICE_QUERY -> reply(
                    hex("0d 0e 32") + byteArrayOf(channels.toByte()) + hex("01 02 03 04") + ByteArray(12) + ByteArray(40) +
                        "v1.19.0-psstcore.1".toByteArray().copyOf(20)
                )
                Cmd.SET_DEVICE_TIME -> reply(hex("00"))
                Cmd.GET_BATT_AND_STORAGE -> reply(hex("0c 68 10"))
                Cmd.GET_CONTACTS -> reply(
                    hex("02 01 00 00 00"),
                    hex("03") + other + hex("01 00 ff") + ByteArray(64) + "Jana".toByteArray().copyOf(32) + ByteArray(16),
                    hex("04 00 00 00 00"),
                )
                Cmd.GET_CHANNEL -> {
                    val i = frame[1].toInt()
                    if (i < channels) {
                        val name = if (i == 0) "Public" else ""
                        val secret = if (i == 0) PsstChannels.publicSecret else ByteArray(16)
                        reply(hex("12") + byteArrayOf(i.toByte()) + name.toByteArray().copyOf(32) + secret)
                    } else {
                        reply(hex("01 02"))
                    }
                }
                Cmd.SYNC_NEXT_MESSAGE -> reply(queue.removeFirstOrNull() ?: hex("0a"))
                Cmd.SEND_TXT_MSG -> reply(hex("06 00 78 56 34 12 10 27 00 00"))
                Cmd.SET_CHANNEL, Cmd.ADD_UPDATE_CONTACT, Cmd.SET_RADIO_PARAMS, Cmd.SEND_CHANNEL_TXT_MSG -> reply(hex("00"))
            }
            return true
        }
    }

    private fun TestScope.newClient(): Pair<PsstCoreClient, FakeRadio> {
        val radio = FakeRadio(this)
        val client = PsstCoreClient(scope = this, write = radio::write, clock = { testScheduler.currentTime })
        radio.client = client
        return client to radio
    }

    @Test
    fun `connect sequence runs in the spec order and fills the snapshot`() = runTest {
        val (client, radio) = newClient()
        radio.queue += hex("10 e6 00 00") + other.copyOf(6) + hex("ff 00 01 00 00 00") + "ahoj".toByteArray()
        val events = async { client.events.toListUntil(1) }
        runCurrent()
        val self = client.start(nowEpochSeconds = 100)
        assertThat(self?.name).isEqualTo("Node")
        assertThat(radio.written).containsExactly(
            Cmd.APP_START, Cmd.DEVICE_QUERY, Cmd.SET_DEVICE_TIME, Cmd.GET_BATT_AND_STORAGE, Cmd.GET_CONTACTS,
            Cmd.GET_CHANNEL, Cmd.GET_CHANNEL, Cmd.GET_CHANNEL, Cmd.SYNC_NEXT_MESSAGE, Cmd.SYNC_NEXT_MESSAGE,
        ).inOrder()
        val s = client.snapshot.value
        assertThat(s.deviceInfo?.firmwareVersion).isEqualTo("v1.19.0-psstcore.1")
        assertThat(s.batteryMilliVolts).isEqualTo(4200)
        assertThat(s.contacts.single().name).isEqualTo("Jana")
        assertThat(s.channels.map { it.name }).containsExactly("Public", "", "").inOrder()
        val got = events.await().single() as CoreEvent.MessageReceived
        assertThat((got.frame as Frame.ContactMessage).text).isEqualTo("ahoj")
    }

    @Test
    fun `channel probing stops at the first error`() = runTest {
        val (client, radio) = newClient()
        radio.channels = 0 // DEVICE_INFO says 0 → probe until ERR
        client.start(100)
        assertThat(radio.written.count { it == Cmd.GET_CHANNEL }).isEqualTo(1)
    }

    @Test
    fun `requests are serialized - one in flight at a time`() = runTest {
        val (client, radio) = newClient()
        val a = async { client.setChannel(1, "A", ByteArray(16) { 1 }) }
        val b = async { client.sendChannel(1, "x") }
        assertThat(a.await()).isTrue()
        assertThat(b.await()).isTrue()
        assertThat(radio.written).containsExactly(Cmd.SET_CHANNEL, Cmd.SEND_CHANNEL_TXT_MSG).inOrder()
        assertThat(client.snapshot.value.channels.single().name).isEqualTo("A")
    }

    @Test
    fun `no answer within 5 s is a timeout and the queue goes on`() = runTest {
        val (client, radio) = newClient()
        radio.silent = true
        val start = testScheduler.currentTime
        assertThat(client.start(1)).isNull()
        assertThat(testScheduler.currentTime - start).isEqualTo(5_000)
        radio.silent = false
        assertThat(client.addContact(other, "Jana", 1)).isTrue()
    }

    @Test
    fun `MSG_WAITING push drains the queue`() = runTest {
        val (client, radio) = newClient()
        radio.queue += hex("11 14 00 00 01 ff 00 05 00 00 00") + "Jana: ahoj".toByteArray()
        val events = async { client.events.toListUntil(1) }
        runCurrent()
        client.onFrame(hex("83"))
        advanceUntilIdle()
        val m = (events.await().single() as CoreEvent.MessageReceived).frame as Frame.ChannelMessage
        assertThat(ChannelText.split(m.text)).isEqualTo(ChannelText.Parts("Jana", "ahoj"))
        assertThat(m.snr).isEqualTo(5f)
    }

    @Test
    fun `direct send returns the expected ack and SEND_CONFIRMED is reported`() = runTest {
        val (client, _) = newClient()
        val outcome = client.sendDirect(other, "ahoj", 1)
        assertThat(outcome).isEqualTo(SendOutcome.Sent(0x12345678, 10_000, false))
        val events = async { client.events.toListUntil(1) }
        runCurrent()
        client.onFrame(hex("82 78 56 34 12 e8 03 00 00"))
        assertThat(events.await().single()).isEqualTo(CoreEvent.SendConfirmed(0x12345678, 1000))
    }

    @Test
    fun `LOG_RX_DATA keeps the last rssi and snr`() = runTest {
        val (client, _) = newClient()
        client.onFrame(hex("88 28 b5 00"))
        assertThat(client.snapshot.value.lastRssi).isEqualTo(-75)
        assertThat(client.snapshot.value.lastSnr).isEqualTo(10f)
    }

    @Test
    fun `delivery tracker confirms by ack and expires after the deadline`() {
        var now = 0L
        val t = DeliveryTracker<String> { now }
        t.expect(1, "a", 3_000) // clamped to 5 s + 2 s
        t.expect(2, "b", 20_000)
        assertThat(t.confirm(2)).isEqualTo("b")
        assertThat(t.confirm(2)).isNull()
        now = 6_999
        assertThat(t.expire()).isEmpty()
        now = 7_000
        assertThat(t.expire()).containsExactly("a")
        assertThat(t.isEmpty()).isTrue()
    }
}

private suspend fun <T> Flow<T>.toListUntil(n: Int): List<T> = take(n).toList()
