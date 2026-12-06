/*
 * PSST (R-2701): channel creation for other features (the announcements channel of a new community).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.r2701

import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.psstl2a.api.PsstChannelCreator
import io.element.android.features.psstl2a.api.R
import io.element.android.features.psstl2a.impl.rooms.PsstChannelCreationFlow
import io.element.android.features.psstl2a.impl.rooms.PsstChannelCreationResult
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstChannelAccess
import io.element.android.libraries.psstl2a.PsstChannelCreationRequest
import io.element.android.services.toolbox.api.strings.StringProvider

@ContributesBinding(SessionScope::class)
class DefaultPsstChannelCreator(
    private val matrixClient: MatrixClient,
    private val service: PsstL2aMatrixService,
    private val stringProvider: StringProvider,
) : PsstChannelCreator {
    override suspend fun createChannel(
        name: String,
        topic: String,
        isPublic: Boolean,
        aliasLocalPart: String,
        communitySpaceId: RoomId?,
    ): Result<RoomId> {
        val request = PsstChannelCreationRequest(
            name = name,
            topic = topic,
            access = if (isPublic) PsstChannelAccess.PUBLIC_LINK else PsstChannelAccess.INVITE_ONLY,
            aliasLocalPart = aliasLocalPart,
            creatorUserID = matrixClient.sessionId.value,
            communitySpaceID = communitySpaceId?.value,
        )
        return when (
            val result = PsstChannelCreationFlow.create(
                request = request,
                service = service,
                discussionName = stringProvider.getString(R.string.psst_channel_discussion_room_name, request.trimmedName),
                discussionTopic = stringProvider.getString(R.string.psst_channel_discussion_room_topic, request.trimmedName),
            )
        ) {
            is PsstChannelCreationResult.Created -> Result.success(result.channelRoomId)
            else -> Result.failure(IllegalStateException("Channel not created: $result"))
        }
    }
}
