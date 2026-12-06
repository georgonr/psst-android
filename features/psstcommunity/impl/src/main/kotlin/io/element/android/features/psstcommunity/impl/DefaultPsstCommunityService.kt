/*
 * PSST (R-2701, A): communities — creation, children, admins, removal, knocking, auto-join of the announcements channel.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstcommunity.impl

import android.content.Context
import android.content.SharedPreferences
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstcommunity.api.PsstCommunityActionResult
import io.element.android.features.psstcommunity.api.PsstCommunityService
import io.element.android.features.psstl2a.api.PsstChannelCreator
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.matrix.api.room.psst.community.PsstRawEvent
import io.element.android.libraries.psstcommunity.PsstCommunityCreationRequest
import io.element.android.libraries.psstcommunity.PsstCommunityEventType
import io.element.android.libraries.psstcommunity.PsstCommunityRemoval
import io.element.android.libraries.psstcommunity.PsstCommunitySpecs
import io.element.android.libraries.psstcommunity.PsstCommunityState
import io.element.android.libraries.psstcommunity.PsstJoinRule
import io.element.android.libraries.psstcommunity.PsstPowerLevels
import io.element.android.libraries.psstcommunity.PsstRemovalTarget
import io.element.android.libraries.psstcommunity.PsstSpaceChild
import io.element.android.libraries.psstcommunity.PsstSpaceLink
import io.element.android.libraries.psstcommunity.PsstSpaceParent
import io.element.android.libraries.psstcommunity.psstViaFor
import io.element.android.libraries.psstl2a.PsstChannelState
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.json.JsonArray
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/** The store of announcement IDs and of the communities whose announcements were auto-joined (only IDs). */
interface PsstCommunityStore {
    fun announcements(spaceId: RoomId): String?
    fun setAnnouncements(spaceId: RoomId, roomId: String?)
    fun isAutoJoined(spaceId: RoomId): Boolean
    fun setAutoJoined(spaceId: RoomId)
}

@ContributesBinding(SessionScope::class)
class PrefsPsstCommunityStore(
    matrixClient: MatrixClient,
    @ApplicationContext context: Context,
) : PsstCommunityStore {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("psst_community_${matrixClient.sessionId.value.hashCode()}", Context.MODE_PRIVATE)

    override fun announcements(spaceId: RoomId): String? = prefs.getString("a|${spaceId.value}", null)
    override fun setAnnouncements(spaceId: RoomId, roomId: String?) =
        prefs.edit().apply { if (roomId == null) remove("a|${spaceId.value}") else putString("a|${spaceId.value}", roomId) }.apply()

    override fun isAutoJoined(spaceId: RoomId): Boolean = prefs.getBoolean("j|${spaceId.value}", false)
    override fun setAutoJoined(spaceId: RoomId) = prefs.edit().putBoolean("j|${spaceId.value}", true).apply()
}

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstCommunityService(
    private val matrixClient: MatrixClient,
    private val service: PsstCommunityMatrixService,
    private val channelCreator: PsstChannelCreator,
    private val store: PsstCommunityStore,
) : PsstCommunityService {
    private val ownUserId get() = service.ownUserId
    private val via get() = psstViaFor(ownUserId)
    private val announcements = ConcurrentHashMap<RoomId, MutableStateFlow<String?>>()

    private fun announcementsState(spaceId: RoomId) = announcements.getOrPut(spaceId) { MutableStateFlow(store.announcements(spaceId)) }

    override suspend fun createCommunity(request: PsstCommunityCreationRequest, announcementsName: String): Result<RoomId> = runCatching {
        require(PsstCommunitySpecs.isValid(request)) { "A community needs a name" }
        val spaceId = service.createRoom(PsstJson.string(PsstCommunitySpecs.createSpaceBody(request))).getOrThrow()
        val channelId = channelCreator.createChannel(
            name = announcementsName,
            topic = "",
            isPublic = false,
            aliasLocalPart = "",
            communitySpaceId = spaceId,
        ).getOrThrow()
        service.sendState(spaceId, PsstCommunityEventType.SPACE_CHILD, channelId.value, PsstSpaceChild.announcements(request.via).json).getOrThrow()
        service.sendState(channelId, PsstCommunityEventType.SPACE_PARENT, spaceId.value, PsstSpaceParent(request.via).json).getOrThrow()
        service.sendState(spaceId, PsstCommunityEventType.COMMUNITY, "", PsstCommunityState(channelId.value).json).getOrThrow()
        rememberAnnouncements(spaceId, channelId.value)
        store.setAutoJoined(spaceId)
        spaceId
    }.onFailure { Timber.e(it, "PSST: community not created") }

    private fun rememberAnnouncements(spaceId: RoomId, roomId: String?) {
        store.setAnnouncements(spaceId, roomId)
        announcementsState(spaceId).value = roomId
    }

    private suspend fun fetchAnnouncements(spaceId: RoomId): Result<String?> =
        service.fetchState(spaceId, PsstCommunityEventType.COMMUNITY).map { PsstCommunityState.fromJson(it)?.announcementsRoomID }
            .onSuccess { rememberAnnouncements(spaceId, it) }

    override fun announcementsFlow(spaceId: RoomId): Flow<RoomId?> =
        announcementsState(spaceId).onStart { fetchAnnouncements(spaceId) }.map { id -> id?.let(::RoomId) }.distinctUntilChanged()

    override suspend fun addChild(spaceId: RoomId, childId: RoomId, openToMembers: Boolean): Result<Unit> = runCatching {
        service.sendState(spaceId, PsstCommunityEventType.SPACE_CHILD, childId.value, PsstSpaceChild(via).json).getOrThrow()
        // The parent link and the join rule only when this user may change them; the room is a child anyway.
        service.sendState(childId, PsstCommunityEventType.SPACE_PARENT, spaceId.value, PsstSpaceParent(via).json)
        if (openToMembers) {
            val rule = service.fetchState(childId, PsstCommunityEventType.JOIN_RULES).getOrNull()?.let(PsstJoinRule::fromJson)
            if (rule == PsstJoinRule.Invite) {
                service.sendState(childId, PsstCommunityEventType.JOIN_RULES, "", PsstJoinRule.restrictedTo(spaceId.value).json)
            }
        }
    }

    override suspend fun removeChild(spaceId: RoomId, childId: RoomId): Result<Unit> = runCatching {
        service.sendState(spaceId, PsstCommunityEventType.SPACE_CHILD, childId.value, PsstSpaceLink.REMOVED_JSON).getOrThrow()
        service.sendState(childId, PsstCommunityEventType.SPACE_PARENT, spaceId.value, PsstSpaceLink.REMOVED_JSON)
    }

    /** Power levels with the room's creators (room version 12: creators outrank everybody and are not in `users`). */
    private suspend fun powerLevels(roomId: RoomId, state: List<PsstRawEvent>? = null): PsstPowerLevels? {
        val events = state ?: service.fetchAllState(roomId).getOrNull()
        val levelsJson = events?.firstOrNull { it.eventType == PsstCommunityEventType.POWER_LEVELS && it.stateKey == "" }?.contentJson
            ?: service.fetchState(roomId, PsstCommunityEventType.POWER_LEVELS).getOrNull()
            ?: return null
        val create = events?.firstOrNull { it.eventType == "m.room.create" }
        val creators = create?.let { event ->
            val content = PsstJson.obj(event.contentJson)
            val version = PsstJson.str(content?.get("room_version"))
            if (version == "12" || version == "org.matrix.hydra.11") {
                setOf(event.sender) + PsstJson.stringsIn(content?.get("additional_creators") as? JsonArray)
            } else {
                emptySet()
            }
        }.orEmpty()
        return PsstPowerLevels.fromJson(levelsJson)?.copy(creators = creators)
    }

    /** The community's child rooms (m.space.child with via) and the discussion rooms of its channels. */
    private suspend fun communityRooms(spaceId: RoomId, spaceState: List<PsstRawEvent>): List<RoomId> {
        val children = spaceState
            .filter { it.eventType == PsstCommunityEventType.SPACE_CHILD && PsstSpaceChild.fromJson(it.contentJson) != null }
            .mapNotNull { it.stateKey?.takeIf { key -> key.startsWith("!") }?.let(::RoomId) }
        val discussions = children.mapNotNull { child ->
            service.fetchState(child, PsstRoomsEventType.CHANNEL).getOrNull()?.let(PsstChannelState::fromJson)?.discussionRoomID?.let(::RoomId)
        }
        return (children + discussions).distinct().filter { it != spaceId }
    }

    override suspend fun admins(spaceId: RoomId): Result<List<String>> = runCatching {
        val levels = powerLevels(spaceId) ?: error("No power levels")
        (levels.usersWithLevel(PsstCommunitySpecs.ADMIN_LEVEL) + levels.creators).distinct().sorted()
    }

    override suspend fun setAdmin(spaceId: RoomId, userId: String, isAdmin: Boolean): Result<PsstCommunityActionResult> = runCatching {
        val level = if (isAdmin) PsstCommunitySpecs.ADMIN_LEVEL else 0
        val spaceState = service.fetchAllState(spaceId).getOrThrow()
        val spaceLevels = powerLevels(spaceId, spaceState) ?: error("No power levels")
        check(spaceLevels.canSetLevel(ownUserId, userId, level)) { "Not allowed in the community" }
        service.sendState(spaceId, PsstCommunityEventType.POWER_LEVELS, "", spaceLevels.settingLevel(userId, level).json).getOrThrow()
        val failed = communityRooms(spaceId, spaceState).filterNot { roomId ->
            val levels = powerLevels(roomId)
            when {
                levels == null -> false
                levels.userLevel(userId) == level -> true
                !levels.canSetLevel(ownUserId, userId, level) -> false
                else -> service.sendState(roomId, PsstCommunityEventType.POWER_LEVELS, "", levels.settingLevel(userId, level).json).isSuccess
            }
        }
        PsstCommunityActionResult(failed)
    }

    override suspend fun removeFromCommunity(spaceId: RoomId, userId: String, reason: String): Result<PsstCommunityActionResult> = runCatching {
        val spaceState = service.fetchAllState(spaceId).getOrThrow()
        suspend fun target(roomId: RoomId, state: List<PsstRawEvent>?): PsstRemovalTarget {
            val membership = state?.firstOrNull { it.eventType == "m.room.member" && it.stateKey == userId }?.contentJson
                ?: service.fetchState(roomId, "m.room.member", userId).getOrNull()
            return PsstRemovalTarget(
                roomID = roomId.value,
                membership = PsstJson.str(PsstJson.obj(membership)?.get("membership")),
                canKick = powerLevels(roomId, state)?.canKick(ownUserId, userId) == true,
            )
        }
        val children = communityRooms(spaceId, spaceState).map { target(it, null) }
        val (kick, notAllowed) = PsstCommunityRemoval.plan(children, target(spaceId, spaceState))
        val failedKicks = kick.filterNot { service.kick(RoomId(it), userId, reason).isSuccess }
        PsstCommunityActionResult((notAllowed + failedKicks).map(::RoomId))
    }

    override suspend fun knock(roomId: RoomId, via: List<String>): Result<Unit> =
        matrixClient.knockRoom(roomId.toRoomIdOrAlias(), message = "", serverNames = via.ifEmpty { this.via }).map { }

    override suspend fun runWhileVisible() {
        combine(matrixClient.roomListService.allRooms.summaries, matrixClient.spaceService.topLevelSpacesFlow) { summaries, topLevel ->
            val joined = summaries.map { it.info }.filter { it.isSpace && it.currentUserMembership == CurrentUserMembership.JOINED }.map { it.id }
            (joined + topLevel.filter { it.state == CurrentUserMembership.JOINED }.map { it.roomId }).toSet()
        }.distinctUntilChanged().collect { spaces ->
            for (spaceId in spaces) {
                if (store.isAutoJoined(spaceId)) continue
                autoJoinAnnouncements(spaceId)
            }
        }
    }

    /** Joins the announcements channel (restricted to the community, so joining works); network errors retry later. */
    internal suspend fun autoJoinAnnouncements(spaceId: RoomId) {
        val announcementsId = fetchAnnouncements(spaceId).getOrElse { return }
        if (announcementsId == null) {
            // Not a psst community (or not set yet): nothing to join.
            store.setAutoJoined(spaceId)
            return
        }
        val roomId = RoomId(announcementsId)
        val membership = matrixClient.getRoomInfo(roomId).getOrNull()?.currentUserMembership
        if (membership == CurrentUserMembership.JOINED || matrixClient.joinRoomByIdOrAlias(roomId.toRoomIdOrAlias(), via).isSuccess) {
            store.setAutoJoined(spaceId)
        }
    }
}
