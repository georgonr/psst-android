/*
 * PSST (R-2612)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.test.room.psst.l2a

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstRoomCreationSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakePsstL2aMatrixService(
    var sendResult: Result<Unit> = Result.success(Unit),
    var createRoomResult: (PsstRoomCreationSpec) -> Result<RoomId> = { Result.success(RoomId("!created${it.name.hashCode()}:psst.pro")) },
) : PsstL2aMatrixService {
    val state = MutableStateFlow<Map<Pair<RoomId, String>, String?>>(emptyMap())
    val account = MutableStateFlow<Map<String, String>>(emptyMap())
    val sentStates = mutableListOf<Triple<RoomId, String, String>>()
    val sentMessages = mutableListOf<Pair<RoomId, String>>()
    val createdRooms = mutableListOf<PsstRoomCreationSpec>()
    private var eventCounter = 0

    fun setState(roomId: RoomId, eventType: String, contentJson: String?) {
        state.value += (roomId to eventType) to contentJson
    }

    override fun stateContentFlow(roomId: RoomId, eventType: String): Flow<String?> = state.map { it[roomId to eventType] }

    override fun cachedStateContent(roomId: RoomId, eventType: String): String? = state.value[roomId to eventType]

    override suspend fun sendState(roomId: RoomId, eventType: String, contentJson: String): Result<Unit> =
        sendResult.onSuccess {
            sentStates += Triple(roomId, eventType, contentJson)
            setState(roomId, eventType, contentJson)
        }

    override suspend fun sendMessage(roomId: RoomId, contentJson: String): Result<EventId> =
        sendResult.map {
            sentMessages += roomId to contentJson
            EventId("\$sent${++eventCounter}")
        }

    override suspend fun createRoom(spec: PsstRoomCreationSpec): Result<RoomId> = createRoomResult(spec).onSuccess { createdRooms += spec }

    override suspend fun accountData(eventType: String): String? = account.value[eventType]

    override suspend fun fetchAccountData(eventType: String): Result<String?> = Result.success(account.value[eventType])

    override suspend fun setAccountData(eventType: String, contentJson: String): Result<Unit> =
        sendResult.onSuccess { account.value += eventType to contentJson }
}
