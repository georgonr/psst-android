/*
 * PSST (R-2701): see PsstCommunityMatrixService.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.impl.room.psst.community

import android.net.Uri
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.core.coroutine.CoroutineDispatchers
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.matrix.impl.room.psst.PsstUnauthorizedException
import io.element.android.libraries.matrix.impl.room.psst.psstWithFreshToken
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.matrix.api.room.psst.community.PsstRawEvent
import io.element.android.libraries.matrix.api.room.psst.community.PsstUnsignedDeviceException
import io.element.android.libraries.matrix.impl.RustMatrixClient
import io.element.android.libraries.matrix.impl.rtc.messageLikeEvents
import io.element.android.libraries.matrix.impl.rtc.stateEventSets
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.RequestConfigOverride
import org.matrix.rustcomponents.sdk.Room
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstCommunityMatrixService(
    private val matrixClient: MatrixClient,
    private val dispatchers: CoroutineDispatchers,
) : PsstCommunityMatrixService {
    private val client: Client get() = (matrixClient as RustMatrixClient).innerClient
    private val retry = RequestConfigOverride(retryLimit = 3uL, timeout = null)
    private val json = Json { ignoreUnknownKeys = true }

    override val ownUserId: String get() = matrixClient.sessionId.value

    private fun roomPath(roomId: RoomId) = "/_matrix/client/v3/rooms/${Uri.encode(roomId.value)}"

    override suspend fun createRoom(bodyJson: String): Result<RoomId> = io {
        val response = request("POST", "/_matrix/client/v3/createRoom", bodyJson) ?: error("no response")
        val roomId = (json.parseToJsonElement(response) as JsonObject)["room_id"]?.let { (it as JsonPrimitive).content } ?: error("no room_id")
        RoomId(roomId)
    }.onFailure { Timber.e(it, "PSST: community not created") }

    override suspend fun sendState(roomId: RoomId, eventType: String, stateKey: String, contentJson: String): Result<Unit> = io {
        // The SDK sends it when it knows the room (local echo of the state); the HTTP call covers rooms it has not synced yet.
        val room = runCatchingExceptions { client.getRoom(roomId.value) }.getOrNull()
        if (room != null) {
            room.use { it.sendStateEventRaw(eventType, stateKey, contentJson, retry) }
        } else {
            request("PUT", "${roomPath(roomId)}/state/${Uri.encode(eventType)}/${Uri.encode(stateKey)}", contentJson)
        }
        Unit
    }.onFailure { Timber.w(it, "PSST: state $eventType not sent") }

    override suspend fun fetchState(roomId: RoomId, eventType: String, stateKey: String): Result<String?> = io {
        request("GET", "${roomPath(roomId)}/state/${Uri.encode(eventType)}/${Uri.encode(stateKey)}", null)
    }

    override suspend fun fetchAllState(roomId: RoomId): Result<List<PsstRawEvent>> = io {
        val response = request("GET", "${roomPath(roomId)}/state", null) ?: return@io emptyList()
        (json.parseToJsonElement(response) as? JsonArray).orEmpty().mapNotNull { element ->
            val event = element as? JsonObject ?: return@mapNotNull null
            PsstRawEvent(
                eventId = event.string("event_id") ?: return@mapNotNull null,
                eventType = event.string("type") ?: return@mapNotNull null,
                sender = event.string("sender").orEmpty(),
                stateKey = event.string("state_key"),
                timestamp = (event["origin_server_ts"] as? JsonPrimitive)?.longOrNull ?: 0,
                contentJson = (event["content"] as? JsonObject)?.toString() ?: "{}",
            )
        }
    }

    override suspend fun kick(roomId: RoomId, userId: String, reason: String?): Result<Unit> = io {
        val body = buildJsonObject {
            put("user_id", userId)
            reason?.let { put("reason", it) }
        }
        request("POST", "${roomPath(roomId)}/kick", body.toString())
        Unit
    }.onFailure { Timber.w(it, "PSST: kick in $roomId failed") }

    override suspend fun sendEvent(roomId: RoomId, eventType: String, contentJson: String): Result<EventId> = io {
        val room = client.getRoom(roomId.value) ?: error("Not a known room: $roomId")
        room.use { EventId(it.sendRaw(eventType, contentJson, retry)) }
    }.recoverCatching { throw it.toUnsignedDeviceException() ?: it }
        .onFailure { Timber.w(it, "PSST: $eventType not sent") }

    /** PSST (R-2701-UX QA, Q4): the SDK's VerifiedUserHasUnsignedDevice refusal as an API exception. */
    private fun Throwable.toUnsignedDeviceException(): PsstUnsignedDeviceException? {
        val text = listOfNotNull(message, (this as? ClientException.Generic)?.details).joinToString(" ")
        return PsstUnsignedDeviceException.fromErrorText(text, ownUserId, cause = this)
    }

    override fun liveEvents(roomId: RoomId, eventType: String): Flow<PsstRawEvent> = withSdkRoom(roomId) { room, emit ->
        room.messageLikeEvents(eventType, dispatchers).collect { event ->
            emit(PsstRawEvent(event.eventId, eventType, event.sender, null, event.originServerTs.toLong(), event.contentJson))
        }
    }

    override fun memberEvents(roomId: RoomId): Flow<List<PsstRawEvent>> = withSdkRoom(roomId) { room, emit ->
        room.stateEventSets("m.room.member", dispatchers).collect { events ->
            emit(events.map { PsstRawEvent(it.eventId, "m.room.member", it.sender, it.stateKey, it.originServerTs.toLong(), it.contentJson) })
        }
    }

    override suspend fun eventTimestamp(roomId: RoomId, eventId: EventId): Long? = withContext(dispatchers.io) {
        runCatchingExceptions {
            client.getRoom(roomId.value)?.use { room -> room.loadOrFetchEvent(eventId.value).use { it.timestamp().toLong() } }
        }.getOrNull()
    }

    private fun <T> withSdkRoom(roomId: RoomId, block: suspend (Room, suspend (T) -> Unit) -> Unit): Flow<T> = channelFlow {
        val room = withContext(dispatchers.io) { runCatchingExceptions { client.getRoom(roomId.value) }.getOrNull() } ?: return@channelFlow
        try {
            block(room) { send(it) }
        } finally {
            room.close()
        }
    }

    private suspend fun <T> io(block: suspend () -> T): Result<T> = withContext(dispatchers.io) { runCatchingExceptions { block() } }

    /** An HTTP call on the homeserver with the session's token: the body, or null on 404 (retried once after a refresh on 401). */
    private suspend fun request(method: String, path: String, body: String?): String? = client.psstWithFreshToken { requestOnce(method, path, body) }

    private fun requestOnce(method: String, path: String, body: String?): String? {
        val session = client.session()
        val connection = URL(session.homeserverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            when (val code = connection.responseCode) {
                in 200..299 -> connection.inputStream.bufferedReader().use { it.readText() }
                404 -> if (method == "GET") null else error("HTTP 404")
                401 -> throw PsstUnauthorizedException("HTTP 401")
                else -> error("HTTP $code ${connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)}")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
