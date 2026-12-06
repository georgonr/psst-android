/*
 * PSST (R-2701, B1, B3): services for the welcome message and for forwarding channel posts with their source.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.api

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstl2a.PsstReceivedWelcome
import io.element.android.libraries.psstl2a.PsstWelcomeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Session scope: the welcome message of groups, channels and communities (the latter in their announcements channel). */
interface PsstWelcomeService {
    /** The welcome state of a room (null = never set). */
    fun stateFlow(roomId: RoomId): Flow<PsstWelcomeState?>

    /** The text of the newest welcome this device knows of in [roomId] (sent or received), for the editor. */
    fun knownText(roomId: RoomId): String?

    /** Sends the welcome event ([text]) and switches it on; null switches it off. */
    suspend fun setWelcome(roomId: RoomId, text: String?): Result<Unit>

    /** The welcome card the room shows to this user (a new member), null = none. */
    fun cardFlow(roomId: RoomId): Flow<PsstReceivedWelcome?>

    /** Closing the card: stored on this device, the card does not come back. */
    fun dismissCard(roomId: RoomId)

    /** Receives welcome events and re-posts the welcome after joins (rooms where this user has PL ≥ 50). */
    suspend fun runWhileVisible()

    companion object {
        val None = object : PsstWelcomeService {
            override fun stateFlow(roomId: RoomId): Flow<PsstWelcomeState?> = flowOf(null)
            override fun knownText(roomId: RoomId): String? = null
            override suspend fun setWelcome(roomId: RoomId, text: String?): Result<Unit> = Result.failure(UnsupportedOperationException())
            override fun cardFlow(roomId: RoomId): Flow<PsstReceivedWelcome?> = flowOf(null)
            override fun dismissCard(roomId: RoomId) = Unit
            override suspend fun runWhileVisible() = Unit
        }
    }
}

/** Room scope: forwarding from a psst channel keeps the source (eu.macet.psst.forwarded_from + text footer). */
interface PsstChannelForwarder {
    /** Whether [roomId] (the room forwarded from) is a channel, so that [forward] must be used. */
    suspend fun isChannel(): Boolean

    /** Forwards the posts [eventIds] of this channel to [toRoomIds], each in order. */
    suspend fun forward(eventIds: List<EventId>, toRoomIds: List<RoomId>): Result<Unit>

    companion object {
        val None = object : PsstChannelForwarder {
            override suspend fun isChannel() = false
            override suspend fun forward(eventIds: List<EventId>, toRoomIds: List<RoomId>): Result<Unit> = Result.failure(UnsupportedOperationException())
        }
    }
}

/** Session scope: creating a channel from another feature (the announcements channel of a community). */
interface PsstChannelCreator {
    /**
     * Creates a channel (+ discussion room); [communitySpaceId] makes a private channel restricted to that community.
     * Returns the channel room.
     */
    suspend fun createChannel(name: String, topic: String, isPublic: Boolean, aliasLocalPart: String, communitySpaceId: RoomId?): Result<RoomId>
}
