/*
 * PSST (R-2701, B3): forwarding the posts of a channel with their source — the original content (newest edit) +
 * eu.macet.psst.forwarded_from, and the footer for text. Sent as m.room.message, encrypted in E2EE rooms. Still blocked
 * by no_forward (L2-12).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.r2701

import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.psstl2a.api.PsstChannelForwarder
import io.element.android.features.psstl2a.api.PsstNoForwardService
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import io.element.android.libraries.matrix.api.room.CreateTimelineParams
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.psstl2a.PsstChannelState
import io.element.android.libraries.psstl2a.PsstForwardedFrom
import io.element.android.libraries.psstl2a.PsstForwarding
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import io.element.android.libraries.psstl2a.PsstRoomsText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

@ContributesBinding(RoomScope::class)
class DefaultPsstChannelForwarder(
    private val room: JoinedRoom,
    private val service: PsstL2aMatrixService,
    private val noForward: PsstNoForwardService,
) : PsstChannelForwarder {
    private fun channel(): PsstChannelState? = PsstChannelState.fromJson(service.cachedStateContent(room.roomId, PsstRoomsEventType.CHANNEL))

    override suspend fun isChannel(): Boolean = channel() != null

    override suspend fun forward(eventIds: List<EventId>, toRoomIds: List<RoomId>): Result<Unit> = runCatching {
        check(!noForward.isEnabledNow(room.roomId)) { "Forwarding is off in this channel" }
        val via = channel()?.via?.ifEmpty { null } ?: listOfNotNull(PsstRoomsText.serverName(room.sessionId.value) ?: "psst.pro")
        val name = room.info().name ?: room.roomId.value
        val contents = eventIds.map { eventId ->
            val current = currentContent(eventId)
            val from = PsstForwardedFrom(eventID = eventId.value, roomID = room.roomId.value, via = via)
            PsstJson.string(PsstForwarding.forwardedContent(current, from, name, PsstPermalinks.event(room.roomId.value, eventId.value, via)))
        }
        for (target in toRoomIds) {
            for (content in contents) service.sendMessage(target, content).getOrThrow()
        }
    }

    /** The post's content as it reads now (the original JSON is decrypted in E2EE rooms). */
    private suspend fun currentContent(eventId: EventId): kotlinx.serialization.json.JsonObject {
        val timeline = room.createTimeline(CreateTimelineParams.Focused(eventId)).getOrThrow()
        return try {
            val item = withTimeout(TIMEOUT_MS) {
                timeline.timelineItems.first { items -> items.any { (it as? MatrixTimelineItem.Event)?.eventId == eventId } }
                    .firstNotNullOf { (it as? MatrixTimelineItem.Event)?.takeIf { event -> event.eventId == eventId } }
            }
            val debugInfo = item.event.timelineItemDebugInfoProvider()
            val original = PsstJson.obj(debugInfo.originalJson) ?: error("No content")
            check(PsstJson.str(original["type"]) in setOf(null, "m.room.message")) { "Only messages are forwarded" }
            PsstForwarding.currentContent(PsstJson.contentOfEvent(debugInfo.originalJson)!!, PsstJson.contentOfEvent(debugInfo.latestEditedJson))
        } finally {
            timeline.close()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
