/*
 * PSST (R-2701, B1): the welcome message — sending it, receiving it, re-posting it after joins, the card.
 *
 * Received welcomes (decrypted, at most a few per room) are kept in the app's private storage, like the topic titles
 * (L2-04), so that the card is there when the new member opens the room later. Per room this device also keeps the
 * time of the newest welcome it knows of, of its own last re-post (≤ 1 per 10 minutes) and whether the card was closed.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.r2701

import android.content.Context
import android.content.SharedPreferences
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstl2a.api.PsstWelcomeService
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.matrix.api.room.psst.community.PsstRawEvent
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstReceivedWelcome
import io.element.android.libraries.psstl2a.PsstWelcomeDisplay
import io.element.android.libraries.psstl2a.PsstWelcomeEventType
import io.element.android.libraries.psstl2a.PsstWelcomeMessage
import io.element.android.libraries.psstl2a.PsstWelcomeRepost
import io.element.android.libraries.psstl2a.PsstWelcomeState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import timber.log.Timber

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstWelcomeService(
    private val matrixClient: MatrixClient,
    private val l2a: PsstL2aMatrixService,
    private val community: PsstCommunityMatrixService,
    @ApplicationContext context: Context,
) : PsstWelcomeService {
    private val ownUserId get() = matrixClient.sessionId.value
    private val prefs: SharedPreferences =
        context.getSharedPreferences("psst_welcome_${matrixClient.sessionId.value.hashCode()}", Context.MODE_PRIVATE)
    private val changes = MutableStateFlow(0)

    private fun SharedPreferences.update(block: SharedPreferences.Editor.() -> Unit) = edit().apply(block).apply()

    // region Store

    internal fun received(roomId: RoomId): List<PsstReceivedWelcome> =
        (PsstJson.obj("""{"a":${prefs.getString("r|${roomId.value}", null) ?: "[]"}}""")?.get("a") as? JsonArray).orEmpty().mapNotNull {
            val obj = it as? JsonObject ?: return@mapNotNull null
            PsstReceivedWelcome(
                eventID = PsstJson.str(obj["e"]) ?: return@mapNotNull null,
                timestamp = PsstJson.long(obj["t"]) ?: return@mapNotNull null,
                body = PsstJson.str(obj["b"]) ?: return@mapNotNull null,
                repostOf = PsstJson.str(obj["r"]),
            )
        }

    private fun record(roomId: RoomId, welcome: PsstReceivedWelcome) {
        val all = (received(roomId).filter { it.eventID != welcome.eventID } + welcome).sortedBy { it.timestamp }.takeLast(KEPT_PER_ROOM)
        val json = buildJsonArray {
            all.forEach { w ->
                add(
                    buildJsonObject {
                        put("e", w.eventID)
                        put("t", w.timestamp)
                        put("b", w.body)
                        w.repostOf?.let { put("r", it) }
                    }
                )
            }
        }
        prefs.update {
            putString("r|${roomId.value}", json.toString())
            putLong("l|${roomId.value}", maxOf(prefs.getLong("l|${roomId.value}", 0), welcome.timestamp))
        }
        changes.value++
    }

    private fun onEvent(roomId: RoomId, event: PsstRawEvent) {
        val message = PsstWelcomeMessage.fromJson(event.contentJson) ?: return
        record(roomId, PsstReceivedWelcome(event.eventId, event.timestamp, message.body, message.repostOf))
    }

    private fun latestWelcomeTimestamp(roomId: RoomId): Long? = prefs.getLong("l|${roomId.value}", 0).takeIf { it > 0 }

    // endregion

    override fun stateFlow(roomId: RoomId): Flow<PsstWelcomeState?> =
        l2a.stateContentFlow(roomId, PsstWelcomeEventType.WELCOME).map { PsstWelcomeState.fromJson(it) }

    override fun knownText(roomId: RoomId): String? = received(roomId).maxByOrNull { it.timestamp }?.body

    override suspend fun setWelcome(roomId: RoomId, text: String?): Result<Unit> {
        if (text == null) return l2a.sendState(roomId, PsstWelcomeEventType.WELCOME, PsstWelcomeState.OFF.json)
        val body = PsstWelcomeMessage.normalizedBody(text) ?: return Result.failure(IllegalArgumentException("empty welcome"))
        val eventId = community.sendEvent(roomId, PsstWelcomeEventType.WELCOME, PsstWelcomeMessage(body).json).getOrElse { return Result.failure(it) }
        record(roomId, PsstReceivedWelcome(eventId.value, System.currentTimeMillis(), body, null))
        return l2a.sendState(roomId, PsstWelcomeEventType.WELCOME, PsstWelcomeState(enabled = true, eventID = eventId.value).json)
    }

    private fun ownJoinTimestamp(members: List<PsstRawEvent>): Long? =
        members.firstOrNull { it.stateKey == ownUserId && membership(it) == "join" }?.timestamp

    override fun cardFlow(roomId: RoomId): Flow<PsstReceivedWelcome?> = channelFlow {
        // While the room is open: its welcome events as they arrive.
        launch { community.liveEvents(roomId, PsstWelcomeEventType.WELCOME).collect { onEvent(roomId, it) } }
        // PSST (R-2701): when the welcome was set (the original's server timestamp) — members from before get no card.
        val welcomeSet = stateFlow(roomId).distinctUntilChanged().map { state ->
            val originalId = state?.eventID?.takeIf { state.enabled } ?: return@map WelcomeSet(enabled = false, timestamp = null)
            val ts = community.eventTimestamp(roomId, EventId(originalId)) ?: received(roomId).firstOrNull { it.eventID == originalId }?.timestamp
            WelcomeSet(enabled = true, timestamp = ts)
        }
        combine(
            changes,
            community.memberEvents(roomId).map(::ownJoinTimestamp).distinctUntilChanged().onStart { emit(null) },
            welcomeSet,
        ) { _, joinedAt, set ->
            if (!set.enabled) return@combine null
            PsstWelcomeDisplay.pick(
                received(roomId),
                joinedAt,
                dismissed = prefs.getBoolean("d|${roomId.value}", false),
                welcomeSetTimestamp = set.timestamp,
            )
        }.distinctUntilChanged().collect { send(it) }
    }

    override fun dismissCard(roomId: RoomId) {
        prefs.update { putBoolean("d|${roomId.value}", true) }
        changes.value++
    }

    // region Background: receive everywhere, re-post where this user may

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun runWhileVisible() = coroutineScope {
        val jobs = mutableMapOf<RoomId, Job>()
        val infos = mutableMapOf<RoomId, RoomInfo>()
        matrixClient.roomListService.allRooms.summaries.collect { summaries ->
            val rooms = summaries.map { it.info }.filter { it.currentUserMembership == CurrentUserMembership.JOINED && !it.isSpace && !it.isDm }
            rooms.forEach { infos[it.id] = it }
            val ids = rooms.map { it.id }.toSet()
            (jobs.keys - ids).forEach { jobs.remove(it)?.cancel() }
            for (id in ids - jobs.keys) {
                jobs[id] = launch {
                    launch { community.liveEvents(id, PsstWelcomeEventType.WELCOME).collect { onEvent(id, it) } }
                    if (ownLevel(infos[id]) >= PsstWelcomeRepost.POSTER_LEVEL) repostAfterJoins(id) { ownLevel(infos[id]) }
                }
            }
        }
    }

    private fun ownLevel(info: RoomInfo?): Int {
        info ?: return 0
        val me = UserId(ownUserId)
        if (info.privilegedCreatorRole && me in info.creators) return CREATOR_LEVEL
        return info.roomPowerLevels?.powerLevelOf(me)?.toInt() ?: 0
    }

    private suspend fun repostAfterJoins(roomId: RoomId, ownLevel: () -> Int) {
        combine(stateFlow(roomId), community.memberEvents(roomId)) { state, members -> state to members }.collectLatest { (state, members) ->
            if (state?.enabled != true || state.eventID == null) return@collectLatest
            val latest = latestWelcomeTimestamp(roomId)
                ?: (community.eventTimestamp(roomId, EventId(state.eventID!!)) ?: System.currentTimeMillis()).also { ts ->
                    prefs.update { putLong("l|${roomId.value}", ts) }
                }
            val now = System.currentTimeMillis()
            val join = members
                .filter { membership(it) == "join" && it.timestamp > now - MAX_JOIN_AGE_MS }
                .filter { PsstWelcomeRepost.isTrigger(state, ownLevel(), ownUserId, it.stateKey.orEmpty(), it.timestamp, latest) }
                .maxByOrNull { it.timestamp } ?: return@collectLatest
            delay(PsstWelcomeRepost.randomDelayMs())
            val lastOwn = prefs.getLong("o|${roomId.value}", 0).takeIf { it > 0 }
            if (!PsstWelcomeRepost.mayRepostNow(join.timestamp, latestWelcomeTimestamp(roomId), lastOwn, System.currentTimeMillis())) return@collectLatest
            val original = received(roomId).maxByOrNull { it.timestamp }
            if (original == null) {
                Timber.w("PSST: welcome of $roomId unknown on this device, not re-posted")
                return@collectLatest
            }
            val repost = PsstWelcomeRepost.repost(PsstWelcomeMessage(original.body, original.repostOf), state.eventID!!)
            community.sendEvent(roomId, PsstWelcomeEventType.WELCOME, repost.json).onSuccess { eventId ->
                val sentAt = System.currentTimeMillis()
                prefs.update { putLong("o|${roomId.value}", sentAt) }
                record(roomId, PsstReceivedWelcome(eventId.value, sentAt, repost.body, repost.repostOf))
            }
        }
    }

    // endregion

    private data class WelcomeSet(val enabled: Boolean, val timestamp: Long?)

    private fun membership(event: PsstRawEvent): String? = PsstJson.str(PsstJson.obj(event.contentJson)?.get("membership"))

    private companion object {
        const val KEPT_PER_ROOM = 3
        const val CREATOR_LEVEL = 150
        const val MAX_JOIN_AGE_MS = 7 * 24 * 60 * 60_000L
    }
}
