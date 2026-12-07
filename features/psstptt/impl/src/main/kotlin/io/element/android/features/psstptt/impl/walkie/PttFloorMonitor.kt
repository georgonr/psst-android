/*
 * PSST (R-2701-UX, A0.4 / A0.5): who speaks in a walkie-talkie this device is not connected to. The device stays in the
 * PTT room after disconnecting, so the floor events keep arriving (silently, room push rule {"actions":[]}); the holder
 * comes from the same floor logic as the connected session (PsstPttFloor: latest take without a release, from a user with
 * an active RTC membership, stale after 65 s).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.psstptt.PsstPttEventType
import io.element.android.libraries.psstptt.PsstPttFloor
import io.element.android.libraries.psstptt.PsstPttFloorEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.ConcurrentHashMap

class PttFloorMonitor(
    private val raw: PsstCommunityMatrixService,
    ownUserId: String,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val ownUserId = ownUserId

    private class Room(val floor: PsstPttFloor, val revision: StateFlow<Long>)

    private val rooms = ConcurrentHashMap<String, Room>()

    private fun room(pttRoomId: RoomId): Room = rooms.getOrPut(pttRoomId.value) {
        val floor = PsstPttFloor(ownUserId)
        val revision = MutableStateFlow(0L)
        raw.liveEvents(pttRoomId, PsstPttEventType.FLOOR)
            .onEach { event ->
                PsstPttFloorEvent.fromJson(event.contentJson)?.let { floor.onEvent(event.sender, it, event.timestamp, clock()) }
                revision.value++
            }
            .stateIn(scope, SharingStarted.Eagerly, null)
        Room(floor, revision)
    }

    /** The user ID holding the floor in [pttRoomId] (null = free), re-evaluated every second while collected. */
    fun holder(pttRoomId: RoomId, activeMembers: Set<String>): Flow<String?> {
        val room = room(pttRoomId)
        val ticks = flow {
            while (true) {
                emit(clock())
                delay(TICK_MS)
            }
        }
        return combine(room.revision, ticks) { _, now ->
            room.floor.remoteHolder(activeMembers, now)?.userID
        }.distinctUntilChanged()
    }

    private companion object {
        const val TICK_MS = 1_000L
    }
}
