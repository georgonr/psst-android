/*
 * PSST (R-2612, L2-02): creating a channel = channel room + discussion room restricted to the channel's members +
 * `eu.macet.psst.channel` in the channel + `eu.macet.psst.channel_discussion` in the discussion room (as iOS
 * PsstChannelCreationFlow). Both rooms are end-to-end encrypted from creation.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.rooms

import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstChannelCreationRequest
import io.element.android.libraries.psstl2a.PsstChannelDiscussionState
import io.element.android.libraries.psstl2a.PsstChannelSpecs
import io.element.android.libraries.psstl2a.PsstChannelState
import io.element.android.libraries.psstl2a.PsstChannelValidationError
import io.element.android.libraries.psstl2a.PsstRoomsEventType

sealed interface PsstChannelCreationResult {
    data class Created(val channelRoomId: RoomId, val discussionRoomId: RoomId) : PsstChannelCreationResult
    data class Invalid(val errors: List<PsstChannelValidationError>) : PsstChannelCreationResult
    data object ChannelRoomFailed : PsstChannelCreationResult
    data object DiscussionRoomFailed : PsstChannelCreationResult
    data object LinkingFailed : PsstChannelCreationResult
}

object PsstChannelCreationFlow {
    suspend fun create(
        request: PsstChannelCreationRequest,
        service: PsstL2aMatrixService,
        discussionName: String,
        discussionTopic: String,
    ): PsstChannelCreationResult {
        val errors = PsstChannelSpecs.validate(request)
        if (errors.isNotEmpty()) return PsstChannelCreationResult.Invalid(errors)
        val channelId = service.createRoom(PsstChannelSpecs.channelRoom(request)).getOrNull()
            ?: return PsstChannelCreationResult.ChannelRoomFailed
        val discussionId = service.createRoom(PsstChannelSpecs.discussionRoom(request, channelId.value, discussionName, discussionTopic)).getOrNull()
            ?: return PsstChannelCreationResult.DiscussionRoomFailed
        val via = listOf(request.serverName)
        val linked1 = service.sendState(
            channelId,
            PsstRoomsEventType.CHANNEL,
            PsstChannelState(discussionRoomID = discussionId.value, via = via).json,
        ).isSuccess
        val linked2 = service.sendState(
            discussionId,
            PsstRoomsEventType.CHANNEL_DISCUSSION,
            PsstChannelDiscussionState(channelRoomID = channelId.value, via = via).json,
        ).isSuccess
        if (!linked1 || !linked2) return PsstChannelCreationResult.LinkingFailed
        return PsstChannelCreationResult.Created(channelId, discussionId)
    }
}
