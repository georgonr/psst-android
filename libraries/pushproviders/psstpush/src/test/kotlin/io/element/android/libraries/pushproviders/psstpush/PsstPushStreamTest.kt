/*
 * PSST (A-PUSH)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class PsstPushStreamTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun lines(vararg lines: String) = MockResponse().setBody(lines.joinToString("\n", postfix = "\n"))

    @Test
    fun `messages are delivered, the last id is kept and duplicates are dropped`() = runTest {
        val store = InMemoryPsstPushStore()
        val received = mutableListOf<Pair<String, String>>()
        val stream = PsstPushStream(store, onMessage = { topic, body -> received += topic to body }, baseUrl = server.url("/_psst/up").toString().trimEnd('/'), clock = { 1_000L })
        server.enqueue(
            lines(
                """{"id":"a1","time":1,"event":"open","topic":"upT"}""",
                """{"id":"m1","time":2,"event":"message","topic":"upT","message":"{\"notification\":{}}"}""",
                """{"id":"k1","time":3,"event":"keepalive","topic":"upT"}""",
                """{"id":"m1","time":2,"event":"message","topic":"upT","message":"{\"notification\":{}}"}""",
                "not json",
            )
        )
        val opened = stream.connectOnce(listOf("upT"))
        assertThat(opened).isTrue()
        assertThat(received).containsExactly("upT" to """{"notification":{}}""")
        assertThat(store.lastMessageId).isEqualTo("m1")
        assertThat(store.lastStreamEventAt).isEqualTo(1_000L)
        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/_psst/up/upT/json?since=10m")
    }

    @Test
    fun `reconnect catches up from the last id, several topics in one stream`() = runTest {
        val store = InMemoryPsstPushStore().apply { lastMessageId = "m9" }
        val stream = PsstPushStream(store, onMessage = { _, _ -> }, baseUrl = server.url("/up").toString().trimEnd('/'))
        server.enqueue(lines("""{"id":"x","event":"open"}"""))
        stream.connectOnce(listOf("upA", "upB"))
        assertThat(server.takeRequest().path).isEqualTo("/up/upA,upB/json?since=m9")
    }

    @Test
    fun `without a message id, the time of the last line is used`() = runTest {
        val store = InMemoryPsstPushStore().apply { lastStreamEventAt = 1_700_000_000_000L }
        val stream = PsstPushStream(store, onMessage = { _, _ -> }, baseUrl = server.url("/up").toString().trimEnd('/'))
        server.enqueue(lines("""{"id":"x","event":"open"}"""))
        stream.connectOnce(listOf("upA"))
        assertThat(server.takeRequest().path).isEqualTo("/up/upA/json?since=1699999940")
    }

    @Test
    fun `an HTTP error is not an open stream`() = runTest {
        val stream = PsstPushStream(InMemoryPsstPushStore(), onMessage = { _, _ -> }, baseUrl = server.url("/up").toString().trimEnd('/'))
        server.enqueue(MockResponse().setResponseCode(403))
        assertThat(stream.connectOnce(listOf("upA"))).isFalse()
    }

    @Test
    fun `backoff doubles up to 5 minutes`() {
        assertThat(PsstPushStream.backoffMs(0)).isEqualTo(2_000L)
        assertThat(PsstPushStream.backoffMs(1)).isEqualTo(4_000L)
        assertThat(PsstPushStream.backoffMs(5)).isEqualTo(64_000L)
        assertThat(PsstPushStream.backoffMs(8)).isEqualTo(300_000L)
        assertThat(PsstPushStream.backoffMs(50)).isEqualTo(300_000L)
    }
}
