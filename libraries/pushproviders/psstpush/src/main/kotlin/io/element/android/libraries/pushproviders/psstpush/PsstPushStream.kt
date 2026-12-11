/*
 * PSST (A-PUSH): the one persistent HTTPS stream of the device to psst's ntfy server:
 * GET {base}/{topic1,topic2…}/json?since=… — one JSON object per line (open, keepalive every ~45 s, message).
 * Reconnects with exponential backoff (2 s … 5 min), at once when the network comes back or changes, and catches up
 * with since=<last ntfy id> (or the time of the last line, or 10m the first time). Message ids are deduplicated.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class PsstPushStream(
    private val store: PsstPushStore,
    private val onMessage: suspend (topic: String, body: String) -> Unit,
    private val baseUrl: String = PsstPushConfig.PUSH_BASE,
    private val client: OkHttpClient = defaultClient(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBackoffMs: Long = MAX_BACKOFF_MS,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private val networkAvailable = MutableStateFlow(true)

    @Volatile private var currentCall: Call? = null

    /** Reconnect now (topics changed, network changed). */
    fun kick() {
        kicks.trySend(Unit)
        currentCall?.cancel()
    }

    fun onNetworkAvailable(available: Boolean) {
        networkAvailable.value = available
        if (available) kick() else currentCall?.cancel()
    }

    fun close() {
        currentCall?.cancel()
    }

    suspend fun run() {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val topics = store.activeTopics()
            if (topics.isEmpty()) {
                PsstPushLog.i("no account uses psst push, stream idle")
                kicks.receive()
                continue
            }
            if (!networkAvailable.value) {
                PsstPushLog.i("waiting for the network")
                networkAvailable.first { it }
            }
            val opened = connectOnce(topics)
            store.connectedAt = 0L
            if (opened) attempt = 0
            val wait = backoffMs(attempt++, maxBackoffMs)
            PsstPushLog.i("stream disconnected, reconnecting in ${wait / 1000} s")
            if (withTimeoutOrNull(wait) { kicks.receive() } != null) attempt = 0
        }
    }

    /** @return true when the server opened the subscription (the backoff starts over). */
    internal suspend fun connectOnce(topics: List<String>): Boolean = withContext(Dispatchers.IO) {
        val url = "$baseUrl/${topics.joinToString(",")}/json?since=${since()}"
        val call = client.newCall(Request.Builder().url(url).header("Accept", "application/x-ndjson").build())
        currentCall = call
        var opened = false
        PsstPushLog.i("stream connecting (${topics.size} topic(s): ${topics.joinToString { PsstPushLog.shortTopic(it) }})")
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    PsstPushLog.w("stream refused: HTTP ${response.code}")
                    return@withContext false
                }
                val source = response.body.source()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    if (handleLine(line)) opened = true
                }
                PsstPushLog.i("stream closed by the server")
            }
        } catch (e: IOException) {
            PsstPushLog.w(if (call.isCanceled()) "stream closed (reconnect / network change)" else "stream failed", e)
        } finally {
            if (currentCall === call) currentCall = null
        }
        opened
    }

    private fun since(): String {
        store.lastMessageId?.let { return it }
        val last = store.lastStreamEventAt
        return if (last > 0L) ((last / 1000) - SINCE_MARGIN_S).toString() else PsstPushConfig.FIRST_SINCE
    }

    /** @return true for the "open" line. */
    internal suspend fun handleLine(line: String): Boolean {
        val obj = try {
            json.parseToJsonElement(line) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: return false
        val now = clock()
        store.lastStreamEventAt = now
        return when (obj.string("event")) {
            "open" -> {
                store.connectedAt = now
                PsstPushLog.i("stream connected")
                true
            }
            "keepalive" -> false
            "message" -> {
                val id = obj.string("id")
                val topic = obj.string("topic")
                val body = obj.string("message")
                if (id != null && !store.markHandled(id)) {
                    PsstPushLog.i("push $id already handled")
                } else if (topic != null && body != null) {
                    PsstPushLog.i("push received id=$id topic=${PsstPushLog.shortTopic(topic)}")
                    onMessage(topic, body)
                }
                if (id != null) store.lastMessageId = id
                false
            }
            else -> {
                PsstPushLog.i("stream event ${obj.string("event")}")
                false
            }
        }
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        const val MAX_BACKOFF_MS = 5 * 60 * 1000L
        private const val SINCE_MARGIN_S = 60

        fun backoffMs(attempt: Int, max: Long = MAX_BACKOFF_MS): Long = (2_000L shl attempt.coerceIn(0, 10)).coerceAtMost(max)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            // keepalive every ~45 s: no line for 100 s = the connection is dead
            .readTimeout(100, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
