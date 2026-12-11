/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.messages.impl.timeline.factories.event

import dev.zacsweers.metro.Inject
import io.element.android.features.location.api.Location
import io.element.android.features.lora.api.PsstLoRaRoomExtension
import io.element.android.features.messages.impl.timeline.model.event.RtcNotificationState
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemEventContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemLegacyCallInviteContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemLocationContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemRtcNotificationContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemStateEventContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemTextContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemUnknownContent
import io.element.android.libraries.dateformatter.api.DateFormatter
import io.element.android.libraries.dateformatter.api.DateFormatterMode
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.timeline.item.event.CallNotifyContent
import io.element.android.libraries.matrix.api.timeline.item.event.EventContent
import io.element.android.libraries.matrix.api.timeline.item.event.EventTimelineItem
import io.element.android.libraries.matrix.api.timeline.item.event.FailedToParseMessageLikeContent
import io.element.android.libraries.matrix.api.timeline.item.event.FailedToParseStateContent
import io.element.android.libraries.matrix.api.timeline.item.event.LegacyCallInviteContent
import io.element.android.libraries.matrix.api.timeline.item.event.LiveLocationContent
import io.element.android.libraries.matrix.api.timeline.item.event.MessageContent
import io.element.android.libraries.matrix.api.timeline.item.event.NoticeMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.PollContent
import io.element.android.libraries.matrix.api.timeline.item.event.ProfileChangeContent
import io.element.android.libraries.matrix.api.timeline.item.event.ProfileDetails
import io.element.android.libraries.matrix.api.timeline.item.event.RedactedContent
import io.element.android.libraries.matrix.api.timeline.item.event.RoomMembershipContent
import io.element.android.libraries.matrix.api.timeline.item.event.StateContent
import io.element.android.libraries.matrix.api.timeline.item.event.StickerContent
import io.element.android.libraries.matrix.api.timeline.item.event.TextMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.UnableToDecryptContent
import io.element.android.libraries.matrix.api.timeline.item.event.UnknownContent
import io.element.android.libraries.matrix.api.timeline.item.event.getDisambiguatedDisplayName
import io.element.android.libraries.psstl2a.PsstChecklist
import io.element.android.libraries.psstl2a.PsstChecklistAggregator
import io.element.android.libraries.psstl2a.PsstReaction
import io.element.android.libraries.ui.strings.CommonStrings
import io.element.android.services.toolbox.api.strings.StringProvider

@Inject
class TimelineItemContentFactory(
    private val messageFactory: TimelineItemContentMessageFactory,
    private val redactedMessageFactory: TimelineItemContentRedactedFactory,
    private val stickerFactory: TimelineItemContentStickerFactory,
    private val pollFactory: TimelineItemContentPollFactory,
    private val utdFactory: TimelineItemContentUTDFactory,
    private val roomMembershipFactory: TimelineItemContentRoomMembershipFactory,
    private val profileChangeFactory: TimelineItemContentProfileChangeFactory,
    private val stateFactory: TimelineItemContentStateFactory,
    private val failedToParseMessageFactory: TimelineItemContentFailedToParseMessageFactory,
    private val failedToParseStateFactory: TimelineItemContentFailedToParseStateFactory,
    private val sessionId: SessionId,
    private val dateFormatter: DateFormatter,
    private val stringProvider: StringProvider,
    // PSST (LORA-CORE): psstCore cards / channel shares are taken in from the timeline and shown as one compact line
    private val psstLoRaRoomExtension: PsstLoRaRoomExtension = PsstLoRaRoomExtension.None,
) {
    suspend fun create(eventTimelineItem: EventTimelineItem): TimelineItemEventContent {
        psstLoRaLine(eventTimelineItem)?.let { return TimelineItemStateEventContent(body = it) }
        return create(
            itemContent = eventTimelineItem.content,
            eventId = eventTimelineItem.eventId,
            isEditable = eventTimelineItem.isEditable,
            sender = eventTimelineItem.sender,
            senderProfile = eventTimelineItem.senderProfile,
        ).withPsstChecklist(eventTimelineItem)
    }

    /**
     * PSST (R-2612, L2-08): a text message carrying `eu.macet.psst.checklist` is shown as a checklist; ticks and
     * additions come from its reactions ("✅ item" / "➕ item"). Anything malformed stays a plain text message.
     */
    private fun TimelineItemEventContent.withPsstChecklist(item: EventTimelineItem): TimelineItemEventContent {
        if (this !is TimelineItemTextContent || !PsstChecklist.bodyMayBeChecklist(body)) return this
        val checklist = runCatching { PsstChecklist.decode(item.timelineItemDebugInfoProvider().originalJson) }.getOrNull() ?: return this
        val reactions = item.reactions.map { reaction ->
            PsstReaction(reaction.key, reaction.senders.map { PsstReaction.Sender(it.senderId.value, it.timestamp) })
        }
        return copy(psstChecklist = PsstChecklistAggregator.aggregate(checklist, item.sender.value, reactions))
    }

    /**
     * PSST (LORA-CORE): a notice / text carrying `eu.macet.psst.meshcore_card` or `eu.macet.psst.meshcore_channel` is
     * offered to LoRa (acceptance rules there) and replaced by "📡 LoRa kontakt prepojený" / "📡 LoRa kanál pripojený: …".
     * Cards from the earlier LoRa design are not special any more: they stay plain messages.
     */
    private suspend fun psstLoRaLine(item: EventTimelineItem): String? {
        val content = item.content as? MessageContent ?: return null
        val body = when (val type = content.type) {
            is NoticeMessageType -> type.body
            is TextMessageType -> type.body
            else -> return null
        }
        // cheap: the bodies of both events start like this (the event JSON is read only for them)
        if (!body.startsWith(PSST_LORA_BODY_PREFIX)) return null
        val json = item.timelineItemDebugInfoProvider().originalJson
        return psstLoRaRoomExtension.timelineLine(json, item.sender.value, item.timestamp)
    }

    suspend fun create(
        itemContent: EventContent,
        eventId: EventId?,
        isEditable: Boolean,
        sender: UserId,
        senderProfile: ProfileDetails,
    ): TimelineItemEventContent {
        val isOutgoing = sessionId == sender
        return when (itemContent) {
            is FailedToParseMessageLikeContent -> failedToParseMessageFactory.create(itemContent)
            is FailedToParseStateContent -> failedToParseStateFactory.create(itemContent)
            is MessageContent -> {
                messageFactory.create(
                    senderId = sender,
                    senderProfile = senderProfile,
                    content = itemContent,
                    eventId = eventId,
                )
            }
            is ProfileChangeContent -> {
                val senderDisambiguatedDisplayName = senderProfile.getDisambiguatedDisplayName(sender)
                profileChangeFactory.create(itemContent, isOutgoing, sender, senderDisambiguatedDisplayName)
            }
            is RedactedContent -> redactedMessageFactory.create(itemContent)
            is RoomMembershipContent -> {
                val senderDisambiguatedDisplayName = senderProfile.getDisambiguatedDisplayName(sender)
                roomMembershipFactory.create(itemContent, isOutgoing, sender, senderDisambiguatedDisplayName)
            }
            is LegacyCallInviteContent -> TimelineItemLegacyCallInviteContent
            is StateContent -> {
                val senderDisambiguatedDisplayName = senderProfile.getDisambiguatedDisplayName(sender)
                stateFactory.create(itemContent, isOutgoing, sender, senderDisambiguatedDisplayName)
            }
            is StickerContent -> stickerFactory.create(itemContent)
            is PollContent -> pollFactory.create(eventId, isEditable, isOutgoing, itemContent)
            is UnableToDecryptContent -> utdFactory.create(itemContent)
            is CallNotifyContent -> TimelineItemRtcNotificationContent(
                callIntent = itemContent.callIntent,
                state = when {
                    itemContent.activeMembers.isNotEmpty() -> {
                        RtcNotificationState.Active(
                            joinedMemberIds = itemContent.activeMembers,
                            isJoined = itemContent.isJoined,
                            callStartTsMillis = itemContent.callStartTsMillis,
                            callIntent = itemContent.callIntent
                        )
                    }
                    else -> {
                        if (itemContent.declinedBy.isEmpty()) {
                            RtcNotificationState.Started
                        } else {
                            RtcNotificationState.Declined(itemContent.declinedBy.any { it == sessionId })
                        }
                    }
                }
            )
            is UnknownContent -> TimelineItemUnknownContent
            is LiveLocationContent -> {
                val lastKnownLocation = itemContent.locations.mapNotNull { beacon ->
                    Location.fromGeoUri(beacon.geoUri)
                }.lastOrNull()

                val endsAt = dateFormatter.format(
                    timestamp = itemContent.endTimestamp,
                    mode = DateFormatterMode.TimeOnly
                )
                // Always create content, location can be null for "loading/waiting" state
                TimelineItemLocationContent(
                    description = itemContent.description?.trimEnd(),
                    assetType = itemContent.assetType,
                    senderId = sender,
                    senderProfile = senderProfile,
                    mode = TimelineItemLocationContent.Mode.Live(
                        lastKnownLocation = lastKnownLocation,
                        isActive = itemContent.isLive,
                        endsAt = stringProvider.getString(CommonStrings.common_ends_at, endsAt),
                        endTimestamp = itemContent.endTimestamp,
                        isOwnUser = sessionId == sender
                    ),
                )
            }
        }
    }
}

// PSST (LORA-CORE): "📡 psst LoRa (psstCore)" / "📡 psst LoRa kanál / channel: <name>"
private const val PSST_LORA_BODY_PREFIX = "📡 psst LoRa"
