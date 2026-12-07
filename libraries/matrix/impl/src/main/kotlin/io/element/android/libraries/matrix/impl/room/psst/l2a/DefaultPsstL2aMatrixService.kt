/*
 * PSST (R-2612, L2-02 … L2-12): see PsstL2aMatrixService.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.impl.room.psst.l2a

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.core.coroutine.CoroutineDispatchers
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.matrix.impl.room.psst.PsstUnauthorizedException
import io.element.android.libraries.matrix.impl.room.psst.psstWithFreshToken
import io.element.android.libraries.matrix.impl.RustMatrixClient
import io.element.android.libraries.matrix.impl.rtc.stateContentSets
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstRoomCreationSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.AllowRule
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.JoinRule
import org.matrix.rustcomponents.sdk.PowerLevels
import org.matrix.rustcomponents.sdk.RequestConfigOverride
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomHistoryVisibility
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstL2aMatrixService(
    private val matrixClient: MatrixClient,
    private val dispatchers: CoroutineDispatchers,
    @ApplicationContext context: Context,
) : PsstL2aMatrixService {
    private val client: Client get() = (matrixClient as RustMatrixClient).innerClient
    private val retry = RequestConfigOverride(retryLimit = 3uL, timeout = null)

    // Last known state contents per room and type (only flags and IDs — psst state never holds message content).
    private val prefs = context.getSharedPreferences("psst_l2a_state_${matrixClient.sessionId.value.hashCode()}", Context.MODE_PRIVATE)
    private val states = ConcurrentHashMap<String, MutableStateFlow<String?>>()
    private val observed = ConcurrentHashMap.newKeySet<String>()

    private fun key(roomId: RoomId, eventType: String) = "${roomId.value}|$eventType"

    private fun stateOf(roomId: RoomId, eventType: String): MutableStateFlow<String?> = states.getOrPut(key(roomId, eventType)) {
        MutableStateFlow(prefs.getString(key(roomId, eventType), null))
    }

    override fun cachedStateContent(roomId: RoomId, eventType: String): String? = stateOf(roomId, eventType).value

    override fun stateContentFlow(roomId: RoomId, eventType: String): Flow<String?> =
        stateOf(roomId, eventType).asStateFlow().onStart {
            // First subscriber: sync listener + server read; later subscribers (room reopened): a fresh server read.
            if (!observe(roomId, eventType)) matrixClient.sessionCoroutineScope.launch { refreshStateContent(roomId, eventType) }
        }

    override suspend fun refreshStateContent(roomId: RoomId, eventType: String): String? = withContext(dispatchers.io) {
        runCatchingExceptions { getJson("/_matrix/client/v3/rooms/${Uri.encode(roomId.value)}/state/${Uri.encode(eventType)}/") }
            .onSuccess { update(roomId, eventType, it) }
            .onFailure { Timber.w(it, "PSST: state $eventType not read from the homeserver") }
        cachedStateContent(roomId, eventType)
    }

    /** Starts observing [eventType] in [roomId]; false = already observed. */
    private fun observe(roomId: RoomId, eventType: String): Boolean {
        if (!observed.add(key(roomId, eventType))) return false
        val scope = matrixClient.sessionCoroutineScope
        scope.launch {
            val room = withContext(dispatchers.io) { runCatchingExceptions { client.getRoom(roomId.value) }.getOrNull() }
            if (room == null) {
                observed.remove(key(roomId, eventType))
                return@launch
            }
            // PSST (R-2701-UX QA): stripped state included, so an invite's eu.macet.psst.walkie marker is seen (A0.2).
            room.stateContentSets(eventType, dispatchers)
                .onEach { events -> events.firstOrNull { it.first == "" }?.let { update(roomId, eventType, it.second) } }
                .onCompletion { room.close() }
                .launchIn(scope)
            // null = 404: the state was never set.
            refreshStateContent(roomId, eventType)
        }
        return true
    }

    private fun update(roomId: RoomId, eventType: String, contentJson: String?) {
        // An empty content is how state is "removed".
        val value = contentJson?.takeIf { PsstJson.obj(it)?.isNotEmpty() == true }
        prefs.edit().apply { if (value == null) remove(key(roomId, eventType)) else putString(key(roomId, eventType), value) }.apply()
        stateOf(roomId, eventType).value = value
    }

    override suspend fun sendState(roomId: RoomId, eventType: String, contentJson: String): Result<Unit> = withRoom(roomId) { room ->
        room.sendStateEventRaw(eventType, "", contentJson, retry)
        update(roomId, eventType, contentJson)
    }

    override suspend fun sendMessage(roomId: RoomId, contentJson: String): Result<EventId> = withRoom(roomId) { room ->
        EventId(room.sendRaw("m.room.message", contentJson, retry))
    }

    override suspend fun createRoom(spec: PsstRoomCreationSpec): Result<RoomId> = withContext(dispatchers.io) {
        runCatchingExceptions {
            val levels = spec.powerLevels
            val params = CreateRoomParameters(
                name = spec.name,
                topic = spec.topic,
                // Always true (DECISIONS L2-01): m.room.encryption in the initial state.
                isEncrypted = spec.isEncrypted,
                isDirect = false,
                // Never listed in the room directory; public channels are joined through their psst.pro link.
                visibility = RoomVisibility.Private,
                preset = if (spec.preset == PsstRoomCreationSpec.Preset.PUBLIC_CHAT) RoomPreset.PUBLIC_CHAT else RoomPreset.PRIVATE_CHAT,
                invite = null,
                avatar = null,
                powerLevelContentOverride = PowerLevels(
                    usersDefault = levels.usersDefault,
                    eventsDefault = levels.eventsDefault,
                    stateDefault = levels.stateDefault,
                    ban = levels.ban,
                    kick = levels.kick,
                    redact = levels.redact,
                    invite = levels.invite,
                    notifications = null,
                    users = mapOf(),
                    events = levels.events,
                ),
                joinRuleOverride = when (val rule = spec.joinRule) {
                    PsstRoomCreationSpec.JoinRule.PublicJoin -> JoinRule.Public
                    PsstRoomCreationSpec.JoinRule.Invite -> JoinRule.Invite
                    is PsstRoomCreationSpec.JoinRule.Restricted -> JoinRule.Restricted(listOf(AllowRule.RoomMembership(rule.roomID)))
                },
                historyVisibilityOverride = when (spec.historyVisibility) {
                    "joined" -> RoomHistoryVisibility.Joined
                    "invited" -> RoomHistoryVisibility.Invited
                    else -> RoomHistoryVisibility.Shared
                },
                canonicalAlias = spec.aliasLocalPart,
                isSpace = false,
            )
            RoomId(client.createRoom(params))
        }.onFailure { Timber.e(it, "PSST: room creation failed") }
    }

    override suspend fun accountData(eventType: String): String? = withContext(dispatchers.io) {
        runCatchingExceptions { client.accountData(eventType) }.getOrNull()
    }

    override suspend fun fetchAccountData(eventType: String): Result<String?> = withContext(dispatchers.io) {
        runCatchingExceptions {
            getJson("/_matrix/client/v3/user/${Uri.encode(matrixClient.sessionId.value)}/account_data/${Uri.encode(eventType)}")
        }
    }

    override suspend fun setAccountData(eventType: String, contentJson: String): Result<Unit> = withContext(dispatchers.io) {
        runCatchingExceptions { client.setAccountData(eventType, contentJson) }
            .onFailure { Timber.e(it, "PSST: account data $eventType not written") }
    }

    /** GET on the homeserver with the session's token: the body, or null on 404 (retried once after a refresh on 401). */
    private suspend fun getJson(path: String): String? = client.psstWithFreshToken { getJsonOnce(path) }

    private fun getJsonOnce(path: String): String? {
        val session = client.session()
        val connection = URL(session.homeserverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.bufferedReader().use { it.readText() }
                404 -> null
                401 -> throw PsstUnauthorizedException("HTTP 401")
                else -> error("HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun <T> withRoom(roomId: RoomId, block: suspend (Room) -> T): Result<T> = withContext(dispatchers.io) {
        runCatchingExceptions {
            val room = client.getRoom(roomId.value) ?: error("Not a known room: $roomId")
            room.use { block(it) }
        }.onFailure { Timber.e(it, "PSST: send to the room failed") }
    }
}
