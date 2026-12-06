/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.impl.spaces

import io.element.android.libraries.core.coroutine.childScope
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.RoomMembershipObserver
import io.element.android.libraries.matrix.api.spaces.LeaveSpaceHandle
import io.element.android.libraries.matrix.api.spaces.SpaceRoom
import io.element.android.libraries.matrix.api.spaces.SpaceRoomList
import io.element.android.libraries.matrix.api.spaces.SpaceService
import io.element.android.libraries.matrix.api.spaces.SpaceServiceFilter
import io.element.android.libraries.matrix.impl.util.cancelAndDestroy
import io.element.android.libraries.psstcommunity.PsstSpaceChild
import io.element.android.libraries.psstcommunity.PsstSpaceLink
import io.element.android.libraries.psstcommunity.PsstSpaceParent
import io.element.android.services.analytics.api.AnalyticsService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SpaceFilterUpdate
import org.matrix.rustcomponents.sdk.SpaceListUpdate
import org.matrix.rustcomponents.sdk.SpaceServiceInterface
import org.matrix.rustcomponents.sdk.SpaceServiceJoinedSpacesListener
import org.matrix.rustcomponents.sdk.SpaceServiceSpaceFiltersListener
import timber.log.Timber
import org.matrix.rustcomponents.sdk.SpaceService as ClientSpaceService

class RustSpaceService(
    private val innerSpaceService: ClientSpaceService,
    private val sessionCoroutineScope: CoroutineScope,
    private val sessionDispatcher: CoroutineDispatcher,
    private val roomMembershipObserver: RoomMembershipObserver,
    private val analyticsService: AnalyticsService,
    /**
     * PSST (R-2701): rooms of the client, to write m.space.child / m.space.parent in the psst format (spec R-2701:
     * child {"via":[server]}, parent {"canonical":true,"via":[server]}, removal {}) instead of the SDK's own; null = SDK.
     */
    private val psstRoom: ((String) -> Room?)? = null,
    private val psstOwnServer: String = "psst.pro",
) : SpaceService {
    private val spaceRoomMapper = SpaceRoomMapper()
    private val spaceFilterMapper = SpaceServiceFilterMapper(spaceRoomMapper)

    override val topLevelSpacesFlow = MutableSharedFlow<List<SpaceRoom>>(replay = 1, extraBufferCapacity = 1)
    private val spaceListUpdateProcessor = SpaceListUpdateProcessor(
        spaceRoomsFlow = topLevelSpacesFlow,
        mapper = spaceRoomMapper,
        analyticsService = analyticsService,
    )

    override val spaceFiltersFlow = MutableSharedFlow<List<SpaceServiceFilter>>(replay = 1, extraBufferCapacity = 1)
    private val spaceFilterUpdateProcessor = SpaceServiceFilterUpdateProcessor(
        spaceFiltersFlow = spaceFiltersFlow,
        mapper = spaceFilterMapper,
    )

    override suspend fun joinedParents(spaceId: RoomId): Result<List<SpaceRoom>> = withContext(sessionDispatcher) {
        runCatchingExceptions {
            innerSpaceService
                .joinedParentsOfChild(spaceId.value)
                .map(spaceRoomMapper::map)
        }
    }

    override suspend fun getSpaceRoom(spaceId: RoomId): SpaceRoom? = withContext(sessionDispatcher) {
        runCatchingExceptions {
            innerSpaceService.getSpaceRoom(spaceId.value)?.let { spaceRoom ->
                spaceRoomMapper.map(spaceRoom)
            }
        }.getOrNull()
    }

    override fun spaceRoomList(id: RoomId): SpaceRoomList {
        val childCoroutineScope = sessionCoroutineScope.childScope(sessionDispatcher, "SpaceRoomListScope-$this")
        return RustSpaceRoomList(
            spaceId = id,
            innerProvider = { innerSpaceService.spaceRoomList(id.value) },
            coroutineScope = childCoroutineScope,
            dispatcher = sessionDispatcher,
            spaceRoomMapper = spaceRoomMapper,
            analyticsService = analyticsService,
        )
    }

    override suspend fun editableSpaces(): Result<List<SpaceRoom>> = withContext(sessionDispatcher) {
        runCatchingExceptions {
            innerSpaceService.editableSpaces().map(spaceRoomMapper::map)
        }
    }

    override fun getLeaveSpaceHandle(spaceId: RoomId): LeaveSpaceHandle {
        return RustLeaveSpaceHandle(
            id = spaceId,
            spaceRoomMapper = spaceRoomMapper,
            roomMembershipObserver = roomMembershipObserver,
            sessionCoroutineScope = sessionCoroutineScope,
            dispatcher = sessionDispatcher,
        ) {
            innerSpaceService.leaveSpace(spaceId.value)
        }
    }

    override suspend fun addChildToSpace(spaceId: RoomId, childId: RoomId): Result<Unit> = withContext(sessionDispatcher) {
        runCatchingExceptions {
            val roomOf = psstRoom
            if (roomOf != null) {
                // PSST (R-2701): the child is listed even when the parent link cannot be set (no power in the child)
                val via = listOf(psstOwnServer)
                roomOf(spaceId.value)!!.use { it.sendStateEventRaw("m.space.child", childId.value, PsstSpaceChild(via).json, null) }
                runCatchingExceptions {
                    roomOf(childId.value)?.use { it.sendStateEventRaw("m.space.parent", spaceId.value, PsstSpaceParent(via).json, null) }
                }
                Unit
            } else {
                innerSpaceService.addChildToSpace(childId = childId.value, spaceId = spaceId.value)
            }
        }
    }

    override suspend fun removeChildFromSpace(spaceId: RoomId, childId: RoomId): Result<Unit> = withContext(sessionDispatcher) {
        runCatchingExceptions {
            val roomOf = psstRoom
            if (roomOf != null) {
                roomOf(spaceId.value)!!.use { it.sendStateEventRaw("m.space.child", childId.value, PsstSpaceLink.REMOVED_JSON, null) }
                runCatchingExceptions {
                    roomOf(childId.value)?.use { it.sendStateEventRaw("m.space.parent", spaceId.value, PsstSpaceLink.REMOVED_JSON, null) }
                }
                Unit
            } else {
                innerSpaceService.removeChildFromSpace(childId = childId.value, spaceId = spaceId.value)
            }
        }
    }

    init {
        innerSpaceService
            .spaceListUpdate()
            .onEach { updates ->
                spaceListUpdateProcessor.postUpdates(updates)
            }
            .launchIn(sessionCoroutineScope)

        innerSpaceService
            .spaceFilterListUpdate()
            .onEach { updates ->
                spaceFilterUpdateProcessor.postUpdates(updates)
            }
            .launchIn(sessionCoroutineScope)
    }
}

internal fun SpaceServiceInterface.spaceListUpdate(): Flow<List<SpaceListUpdate>> =
    callbackFlow {
        val listener = object : SpaceServiceJoinedSpacesListener {
            override fun onUpdate(roomUpdates: List<SpaceListUpdate>) {
                trySendBlocking(roomUpdates)
            }
        }
        Timber.d("Open spaceDiffFlow for SpaceServiceInterface ${this@spaceListUpdate}")
        val taskHandle = subscribeToTopLevelJoinedSpaces(listener)
        awaitClose {
            Timber.d("Close spaceDiffFlow for SpaceServiceInterface ${this@spaceListUpdate}")
            taskHandle.cancelAndDestroy()
        }
    }.catch {
        Timber.d(it, "spaceDiffFlow() failed")
    }.buffer(Channel.UNLIMITED)

internal fun SpaceServiceInterface.spaceFilterListUpdate(): Flow<List<SpaceFilterUpdate>> =
    callbackFlow {
        val listener = object : SpaceServiceSpaceFiltersListener {
            override fun onUpdate(filterUpdates: List<SpaceFilterUpdate>) {
                trySendBlocking(filterUpdates)
            }
        }
        Timber.d("Open spaceFilterDiffFlow for SpaceServiceInterface ${this@spaceFilterListUpdate}")
        val taskHandle = subscribeToSpaceFilters(listener)
        awaitClose {
            Timber.d("Close spaceFilterDiffFlow for SpaceServiceInterface ${this@spaceFilterListUpdate}")
            taskHandle.cancelAndDestroy()
        }
    }.catch {
        Timber.d(it, "spaceFilterListUpdate() failed")
    }.buffer(Channel.UNLIMITED)
