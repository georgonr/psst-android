/*
 * PSST (R-2701-UX, A0 / A2): the walkie-talkie list and rooms of a session.
 *
 *   list       the room list's summaries (joined + invited, never a PTT room, never a space), each room's
 *              eu.macet.psst.ptt (and the eu.macet.psst.walkie marker while ptt is not set), then, for the rooms
 *              whose PTT room this device has joined, the MatrixRTC memberships of the PTT room (who is connected)
 *              and the floor holder (PttFloorMonitor, or the connected session's floor)
 *   create     createRoom with the marker (PsstWalkieSpecs), m.direct for 1:1, m.space.child for a community room,
 *              then the existing enable flow (PsstPttService.setEnabled); when step 2 fails the walkie room screen
 *              finishes it (finishSetupIfNeeded)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstl2b.api.PsstL2bService
import io.element.android.features.psstptt.api.PsstPttHiddenRooms
import io.element.android.features.psstptt.api.PsstPttService
import io.element.android.features.psstptt.api.PsstPttSessionManager
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.features.psstptt.api.PsstWalkieChoice
import io.element.android.features.psstptt.api.PsstWalkieItem
import io.element.android.features.psstptt.api.PsstWalkiePerson
import io.element.android.features.psstptt.api.PsstWalkieRoomInfo
import io.element.android.features.psstptt.api.PsstWalkieService
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.MatrixPatterns
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.room.StateEventType
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.matrix.api.roomlist.LatestEventValue
import io.element.android.libraries.matrix.api.roomlist.RoomSummary
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstptt.PsstPttEventType
import io.element.android.libraries.psstptt.PsstPttState
import io.element.android.libraries.psstptt.PsstWalkieDirectCandidate
import io.element.android.libraries.psstptt.PsstWalkieEventType
import io.element.android.libraries.psstptt.PsstWalkieKind
import io.element.android.libraries.psstptt.PsstWalkieList
import io.element.android.libraries.psstptt.PsstWalkieListRoom
import io.element.android.libraries.psstptt.PsstWalkieMarker
import io.element.android.libraries.psstptt.PsstWalkieSpecs
import io.element.android.libraries.psstptt.PsstWalkieStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import timber.log.Timber
import kotlin.jvm.optionals.getOrNull
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstWalkieService(
    private val matrixClient: MatrixClient,
    private val raw: PsstCommunityMatrixService,
    private val l2a: PsstL2aMatrixService,
    private val l2b: PsstL2bService,
    private val hiddenRooms: PsstPttHiddenRooms,
    private val pttService: PsstPttService,
    private val sessionManager: PsstPttSessionManager,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
) : PsstWalkieService {
    private val floorMonitor = PttFloorMonitor(raw, matrixClient.sessionId.value, sessionScope)
    private val names = ConcurrentHashMap<String, String>()

    /** One room of the list before the live status. */
    private data class Base(val summary: RoomSummary, val ptt: PsstPttState?, val marker: PsstWalkieMarker?) {
        val info: RoomInfo get() = summary.info
        val isInvite get() = info.currentUserMembership == CurrentUserMembership.INVITED
        val pttRoomId: RoomId? get() = ptt?.takeIf { it.isUsable }?.roomID?.let(::RoomId)
    }

    /** The live status of the PTT room of a listed room. */
    private data class Live(val base: Base, val hasJoinedPttRoom: Boolean, val connected: List<UserId>, val speaker: String?)

    private fun pttStateFlow(roomId: RoomId): Flow<PsstPttState?> = pttService.stateFlow(roomId)

    private fun markerFlow(roomId: RoomId): Flow<PsstWalkieMarker?> =
        l2a.stateContentFlow(roomId, PsstWalkieEventType.WALKIE).map { PsstWalkieMarker.fromJson(it) }.distinctUntilChanged()

    private fun baseFlow(summary: RoomSummary): Flow<Base> = pttStateFlow(summary.roomId).distinctUntilChanged().flatMapLatest { ptt ->
        // The marker only matters while the walkie-talkie was never set up (and for invites, where ptt can't be read).
        if (ptt == null) markerFlow(summary.roomId).map { Base(summary, null, it) } else flowOf(Base(summary, ptt, null))
    }

    private fun isCandidate(info: RoomInfo): Boolean =
        !info.isSpace &&
            !hiddenRooms.isHidden(info) &&
            (info.currentUserMembership == CurrentUserMembership.JOINED || info.currentUserMembership == CurrentUserMembership.INVITED)

    private val bases: Flow<List<Base>> = matrixClient.roomListService.allRooms.summaries
        .map { summaries -> summaries.filter { isCandidate(it.info) } }
        .distinctUntilChanged { old, new -> old.map { it.roomId to it.info.currentUserMembership } == new.map { it.roomId to it.info.currentUserMembership } }
        .flatMapLatest { summaries -> combineAll(summaries.map(::baseFlow)) }

    /** The connected walkie-talkie's room (changes only on connect / disconnect, not on every floor update). */
    private val connectedRoom: Flow<RoomId?> = sessionManager.state.map { it?.parentRoomId }.distinctUntilChanged()

    private fun liveFlow(base: Base, connectedHere: Boolean): Flow<Live> {
        val pttRoomId = base.pttRoomId ?: return flowOf(Live(base, false, emptyList(), null))
        return matrixClient.getRoomInfoFlow(pttRoomId).flatMapLatest { optional ->
            val info = optional.getOrNull()
            if (info?.currentUserMembership != CurrentUserMembership.JOINED) {
                flowOf(Live(base, false, emptyList(), null))
            } else {
                val connected = info.activeRoomCallParticipants.toList()
                if (connectedHere) {
                    // The connected session's own floor logic.
                    sessionManager.state.map { here ->
                        val speaker = when (val floor = here?.floor) {
                            // PSST (R-2701-UX QA): the holder's user ID, not the display name (name() resolves it;
                            // a name here crashed with "is not a valid user id" and never highlighted the speaker).
                            is PsstPttSessionState.Floor.Receiving -> floor.userId
                            is PsstPttSessionState.Floor.Busy -> floor.userId
                            is PsstPttSessionState.Floor.Transmitting -> matrixClient.sessionId.value
                            else -> null
                        }
                        Live(base, true, connected, speaker)
                    }.distinctUntilChanged()
                } else {
                    floorMonitor.holder(pttRoomId, connected.map { it.value }.toSet()).map { Live(base, true, connected, it) }
                }
            }
        }
    }

    /**
     * PSST (R-2701-UX QA): eu.macet.psst.ptt is not in the sliding sync's required state, so a walkie-talkie turned on
     * (or off) in an existing group by an admin elsewhere only showed up after the list was re-subscribed. While the
     * list is shown, the state of the most recent rooms is re-read now and then.
     */
    private suspend fun refreshPttStates() {
        matrixClient.roomListService.allRooms.summaries.first()
            .filter { it.info.currentUserMembership == CurrentUserMembership.JOINED && !it.info.isSpace && !hiddenRooms.isHidden(it.info) }
            .sortedByDescending { it.latestEventTimestamp ?: 0L }
            .take(REFRESH_ROOMS)
            .forEach { l2a.refreshStateContent(it.roomId, PsstPttEventType.PTT) }
    }

    override val items: Flow<List<PsstWalkieItem>> = channelFlow {
        launch {
            while (isActive) {
                delay(REFRESH_INTERVAL_MS)
                refreshPttStates()
            }
        }
        itemsOnce.collect { send(it) }
    }.shareIn(sessionScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val itemsOnce: Flow<List<PsstWalkieItem>> = combine(bases, connectedRoom) { list, here -> list to here }
        .flatMapLatest { (list, session) ->
            val listed = list.filter { base ->
                PsstWalkieList.isListed(
                    PsstWalkieListRoom(
                        roomId = base.info.id.value,
                        isPttRoom = false,
                        isInvite = base.isInvite,
                        hasMarker = base.marker != null,
                        ptt = base.ptt,
                        lastActivity = 0,
                    )
                )
            }
            combineAll(listed.map { liveFlow(it, connectedHere = session == it.info.id) }).map { lives -> lives to session }
        }
        .mapLatest { (lives, session) ->
            val rows = lives.map { live ->
                val iAmConnected = session == live.base.info.id
                PsstWalkieListRoom(
                    roomId = live.base.info.id.value,
                    isPttRoom = false,
                    isInvite = live.base.isInvite,
                    hasMarker = live.base.marker != null,
                    ptt = live.base.ptt,
                    lastActivity = live.base.summary.latestEventTimestamp ?: 0L,
                    iAmConnected = iAmConnected,
                    connectedCount = live.connected.size,
                ) to live
            }
            val byId = rows.associate { it.first.roomId to it }
            PsstWalkieList.build(rows.map { it.first }).mapNotNull { row ->
                val live = byId[row.roomId]?.second ?: return@mapNotNull null
                val info = live.base.info
                PsstWalkieItem(
                    roomId = info.id,
                    name = info.name ?: info.rawName ?: info.id.value,
                    avatarUrl = info.avatarUrl,
                    isInvite = live.base.isInvite,
                    needsSetup = PsstWalkieList.needsSetup(live.base.marker != null, live.base.ptt),
                    iAmConnected = row.iAmConnected,
                    status = PsstWalkieStatus.of(
                        hasJoinedPttRoom = live.hasJoinedPttRoom,
                        connectedNames = live.connected.map { name(info.id, it.value) },
                        speaker = live.speaker?.let { name(info.id, it) },
                    ),
                )
            }
        }

    override fun roomInfo(roomId: RoomId): Flow<PsstWalkieRoomInfo?> =
        combine(matrixClient.getRoomInfoFlow(roomId), pttStateFlow(roomId), markerFlow(roomId), connectedRoom) { info, ptt, marker, here ->
            Quad(info.getOrNull(), ptt, marker, here == roomId)
        }.flatMapLatest { (info, ptt, marker, connectedHere) ->
            if (info == null) return@flatMapLatest flowOf(null)
            val base = Base(RoomSummary(info, LatestEventValue.None), ptt, marker)
            liveFlow(base, connectedHere).mapLatest { live ->
                PsstWalkieRoomInfo(
                    roomId = roomId,
                    name = info.name ?: info.rawName ?: roomId.value,
                    avatarUrl = info.avatarUrl,
                    isEnabled = ptt?.isUsable == true,
                    needsSetup = PsstWalkieList.needsSetup(marker != null, ptt),
                    isAdmin = isAdmin(roomId),
                    hasJoinedPttRoom = live.hasJoinedPttRoom,
                    connected = live.connected.map { userId ->
                        PsstWalkiePerson(
                            userId = userId,
                            name = name(roomId, userId.value),
                            avatarUrl = avatar(roomId, userId),
                            isSpeaking = live.speaker == userId.value,
                        )
                    },
                    speaker = live.speaker?.let { name(roomId, it) },
                )
            }
        }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    /** May send eu.macet.psst.ptt (PL ≥ 50, or a room v12 creator). */
    private suspend fun isAdmin(roomId: RoomId): Boolean = canSend(roomId, StateEventType.Custom(PsstPttEventType.PTT))

    private suspend fun canSend(roomId: RoomId, type: StateEventType): Boolean {
        val room = matrixClient.getJoinedRoom(roomId) ?: return false
        return try {
            room.roomPermissions().getOrNull()?.use { it.canOwnUserSendState(type) } == true
        } finally {
            room.destroy()
        }
    }

    /** „Hovorí <meno>“: my custom name (L2-19) or the display name in the room. */
    private suspend fun name(roomId: RoomId, userId: String): String {
        if (userId == matrixClient.sessionId.value) return names.getOrPut(userId) { matrixClient.getUserProfile().getOrNull()?.displayName ?: userId }
        names[userId]?.let { return it }
        // PSST (R-2701-UX QA): never build a UserId from anything else (it throws).
        if (!MatrixPatterns.isUserId(userId)) return userId
        val room = matrixClient.getJoinedRoom(roomId)
        val original = try {
            room?.userDisplayName(UserId(userId))?.getOrNull()
        } finally {
            room?.destroy()
        }
        val name = l2b.personName(UserId(userId), original) ?: original ?: userId
        names[userId] = name
        return name
    }

    private suspend fun avatar(roomId: RoomId, userId: UserId): String? {
        val room = matrixClient.getJoinedRoom(roomId) ?: return null
        return try {
            room.userAvatarUrl(userId).getOrNull()
        } finally {
            room.destroy()
        }
    }

    // --- create -------------------------------------------------------------------------------------------------

    override suspend fun openOrCreateDirect(userId: UserId): Result<RoomId> = runCatching {
        reusableDirect(userId)?.let { return@runCatching it }
        val roomId = raw.createRoom(PsstJson.string(PsstWalkieSpecs.directBody(userId.value))).getOrThrow()
        addToDirect(userId, roomId)
        logCreated(roomId, PsstWalkieKind.DIRECT)
        setUp(roomId)
        roomId
    }.onFailure { Timber.e(it, "PSST: 1:1 walkie-talkie not created") }

    /** A0.3: a joined or invited room with marker kind direct whose only other member (joined or invited) is [userId]. */
    private suspend fun reusableDirect(userId: UserId): RoomId? {
        val summaries = matrixClient.roomListService.allRooms.summaries.first()
        val candidates = summaries.map { it.info }
            .filter { info ->
                (info.currentUserMembership == CurrentUserMembership.JOINED || info.currentUserMembership == CurrentUserMembership.INVITED) &&
                    !info.isSpace && info.joinedMembersCount + info.invitedMembersCount <= 2 && info.heroes.any { it.userId == userId }
            }
            .map { info ->
                val marker = PsstWalkieMarker.fromJson(l2a.cachedStateContent(info.id, PsstWalkieEventType.WALKIE))
                    ?: PsstWalkieMarker.fromJson(raw.fetchState(info.id, PsstWalkieEventType.WALKIE).getOrNull())
                PsstWalkieDirectCandidate(info.id.value, marker?.kind, info.heroes.map { it.userId.value }.toSet())
            }
        return PsstWalkieList.reusableDirect(candidates, userId.value)?.let(::RoomId)
    }

    /** Adds [roomId] to m.direct the way the platform does for DMs. */
    private suspend fun addToDirect(userId: UserId, roomId: RoomId) {
        val current = l2a.fetchAccountData("m.direct").getOrNull()?.let { PsstJson.obj(it) } ?: JsonObject(emptyMap())
        val rooms = PsstJson.stringsIn(current[userId.value]) + roomId.value
        val updated = JsonObject(current + (userId.value to JsonArray(rooms.distinct().map(::JsonPrimitive))))
        l2a.setAccountData("m.direct", updated.toString()).onFailure { Timber.w(it, "PSST: m.direct not updated") }
    }

    override suspend fun createGroup(name: String, invite: List<UserId>): Result<RoomId> = runCatching {
        val roomId = raw.createRoom(PsstJson.string(PsstWalkieSpecs.groupBody(name, invite.map { it.value }))).getOrThrow()
        logCreated(roomId, PsstWalkieKind.GROUP)
        setUp(roomId)
        roomId
    }.onFailure { Timber.e(it, "PSST: walkie-talkie room not created") }

    override suspend fun createForCommunity(spaceId: RoomId, name: String): Result<RoomId> = runCatching {
        val roomId = raw.createRoom(PsstJson.string(PsstWalkieSpecs.communityBody(name, spaceId.value))).getOrThrow()
        raw.sendState(spaceId, "m.space.child", roomId.value, PsstJson.string(PsstWalkieSpecs.spaceChildContent()))
            .onFailure { Timber.w(it, "PSST: walkie-talkie room not added to the community") }
        logCreated(roomId, PsstWalkieKind.COMMUNITY)
        setUp(roomId)
        roomId
    }.onFailure { Timber.e(it, "PSST: community walkie-talkie not created") }

    override suspend fun enable(roomId: RoomId): Result<Unit> = pttService.setEnabled(roomId, true)

    /** Step 2 after createRoom: the room must be known to the SDK first. A failure is finished on open. */
    private suspend fun setUp(roomId: RoomId) {
        awaitJoined(roomId)
        pttService.setEnabled(roomId, true).onFailure { Timber.w(it, "PSST: walkie-talkie set up later") }
    }

    private fun logCreated(roomId: RoomId, kind: PsstWalkieKind) {
        Timber.d("PSST: walkie-talkie $roomId created (${kind.wire})")
    }

    private suspend fun awaitJoined(roomId: RoomId) {
        repeat(AWAIT_ATTEMPTS) {
            val room = matrixClient.getJoinedRoom(roomId)
            if (room != null) {
                room.destroy()
                return
            }
            delay(AWAIT_DELAY_MS)
        }
    }

    override suspend fun finishSetupIfNeeded(roomId: RoomId) {
        val ptt = raw.fetchState(roomId, PsstPttEventType.PTT).getOrNull()?.let(PsstPttState::fromJson)
        if (ptt != null) return
        val marker = raw.fetchState(roomId, PsstWalkieEventType.WALKIE).getOrNull()?.let(PsstWalkieMarker::fromJson) ?: return
        if (!isAdmin(roomId)) return
        Timber.i("PSST: finishing the walkie-talkie set up of $roomId (${marker.kind?.wire})")
        pttService.setEnabled(roomId, true)
    }

    // --- choices ------------------------------------------------------------------------------------------------

    override suspend fun adminCommunities(): List<PsstWalkieChoice> {
        // PSST (R-2701-UX QA): the room list may hold no spaces; the space service's top-level spaces are added (as the
        // community service does), otherwise "Pre komunitu" said "you manage no community" to a community admin.
        val fromList = matrixClient.roomListService.allRooms.summaries.first().map { it.info }
            .filter { it.isSpace && it.currentUserMembership == CurrentUserMembership.JOINED }
            .map { PsstWalkieChoice(it.id, it.name ?: it.id.value, it.avatarUrl) }
        val topLevel = matrixClient.spaceService.topLevelSpacesFlow.first()
            .filter { it.state == CurrentUserMembership.JOINED }
            .map { PsstWalkieChoice(it.roomId, it.displayName, it.avatarUrl) }
        val spaces = (fromList + topLevel).distinctBy { it.roomId }
        val admin = spaces.filter { canSend(it.roomId, StateEventType.SpaceChild) }
        Timber.d("PSST walkie: %d communities, %d where I am an admin", spaces.size, admin.size)
        return admin.sortedBy { it.name.lowercase() }
    }

    override suspend fun adminRoomsOf(spaceId: RoomId): List<PsstWalkieChoice> {
        val children = raw.fetchAllState(spaceId).getOrNull().orEmpty()
            .filter { it.eventType == "m.space.child" && PsstJson.obj(it.contentJson)?.isNotEmpty() == true }
            .mapNotNull { it.stateKey?.takeIf { key -> key.startsWith("!") } }
            .toSet()
        val joined = matrixClient.roomListService.allRooms.summaries.first().map { it.info }
            .filter { it.id.value in children && it.currentUserMembership == CurrentUserMembership.JOINED && !it.isSpace && !hiddenRooms.isHidden(it) }
        return joined.filter { info ->
            val ptt = PsstPttState.fromJson(l2a.refreshStateContent(info.id, PsstPttEventType.PTT))
            ptt?.enabled != true && isAdmin(info.id)
        }.map { PsstWalkieChoice(it.id, it.name ?: it.id.value, it.avatarUrl) }.sortedBy { it.name.lowercase() }
    }

    override suspend fun people(query: String): List<PsstWalkiePerson> {
        val me = matrixClient.sessionId
        val known = matrixClient.roomListService.allRooms.summaries.first()
            .filter { it.info.currentUserMembership == CurrentUserMembership.JOINED && !it.info.isSpace && !hiddenRooms.isHidden(it.info) }
            .sortedByDescending { if (it.info.isDm) 1 else 0 }
            .flatMap { it.info.heroes }
            .filter { it.userId != me }
            .distinctBy { it.userId }
            .map { PsstWalkiePerson(it.userId, l2b.personName(it.userId, it.displayName) ?: it.displayName ?: it.userId.value, it.avatarUrl, false) }
        val q = query.trim()
        if (q.isEmpty()) return known
        val local = known.filter { it.name.contains(q, ignoreCase = true) || it.userId.value.contains(q, ignoreCase = true) }
        val remote = matrixClient.searchUsers(q, SEARCH_LIMIT).getOrNull()?.results.orEmpty()
            .filter { it.userId != me && local.none { p -> p.userId == it.userId } }
            .map { PsstWalkiePerson(it.userId, it.displayName ?: it.userId.value, it.avatarUrl, false) }
        // PSST (R-2701-UX QA): the server's user directory is off (D88), so a typed account name ("jana", "@jana" or
        // "@jana:psst.pro") is looked up as that exact user, like the start-chat search does; shown only if it exists.
        val exact = psstWalkieExactUserId(q, me.value)
            ?.takeIf { id -> (local + remote).none { it.userId == id } }
            ?.let { id -> matrixClient.getProfile(id).getOrNull() }
            ?.let { PsstWalkiePerson(it.userId, it.displayName ?: it.userId.value, it.avatarUrl, false) }
        return listOfNotNull(exact) + local + remote
    }

    override suspend fun acceptInvite(roomId: RoomId): Result<Unit> = matrixClient.joinRoom(roomId).map { }

    override suspend fun declineInvite(roomId: RoomId): Result<Unit> =
        matrixClient.getRoom(roomId)?.leave() ?: Result.failure(IllegalStateException("Unknown room $roomId"))

    private companion object {
        const val AWAIT_ATTEMPTS = 40
        const val AWAIT_DELAY_MS = 500L
        const val SEARCH_LIMIT = 20L
        const val REFRESH_INTERVAL_MS = 20_000L
        const val REFRESH_ROOMS = 40
    }
}

/** combine() of a dynamic list that also emits for an empty one. */
internal inline fun <reified T> combineAll(flows: List<Flow<T>>): Flow<List<T>> =
    if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { it.toList() }

private val PSST_WALKIE_LOCALPART = Regex("[a-z0-9._=/+-]+")

/**
 * PSST (R-2701-UX QA): the exact user a typed query names: "jana" / "@jana" → @jana:<my server>, "@jana:server" as is.
 * Null for anything else and for myself.
 */
internal fun psstWalkieExactUserId(query: String, myUserId: String): UserId? {
    val q = query.trim().lowercase()
    val full = if (q.contains(':')) {
        q.takeIf { it.startsWith("@") }
    } else {
        val localpart = q.removePrefix("@")
        val server = myUserId.substringAfter(':', "")
        if (localpart.isEmpty() || server.isEmpty()) null else "@$localpart:$server"
    } ?: return null
    val localpart = full.removePrefix("@").substringBefore(':')
    val server = full.substringAfter(':', "")
    if (!PSST_WALKIE_LOCALPART.matches(localpart) || server.isEmpty() || server.contains(' ')) return null
    return UserId(full).takeIf { it.value != myUserId }
}
