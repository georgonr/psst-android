/*
 * PSST (R-2612, L2-14): what of a decrypted timeline item goes into the local index (text, caption or file name; kind
 * for the filters; sender name with my custom name). Redacted items are removed. Undecryptable items are skipped.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.search

import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.item.event.AudioMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.EmoteMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.FileMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.ImageMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.LocationMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.MessageContent
import io.element.android.libraries.matrix.api.timeline.item.event.NoticeMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.PollContent
import io.element.android.libraries.matrix.api.timeline.item.event.ProfileDetails
import io.element.android.libraries.matrix.api.timeline.item.event.RedactedContent
import io.element.android.libraries.matrix.api.timeline.item.event.StickerContent
import io.element.android.libraries.matrix.api.timeline.item.event.TextMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.VideoMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.VoiceMessageType
import io.element.android.libraries.psstl2b.search.IndexedMessage
import io.element.android.libraries.psstl2b.search.IndexedMessageKind
import io.element.android.libraries.psstl2b.search.SearchIndexFeeder

object TimelineIndexing {
    fun feedItems(
        roomId: String,
        roomName: String,
        items: List<MatrixTimelineItem>,
        senderName: (userId: String, original: String?) -> String,
    ): List<SearchIndexFeeder.Item> = items.mapNotNull { item ->
        val event = (item as? MatrixTimelineItem.Event)?.event ?: return@mapNotNull null
        val eventId = event.eventId?.value ?: return@mapNotNull null // local echoes come back with an ID
        val (kind, body) = when (val content = event.content) {
            is RedactedContent -> return@mapNotNull SearchIndexFeeder.Item.Removed(eventId)
            is MessageContent -> when (val type = content.type) {
                is TextMessageType -> IndexedMessageKind.TEXT to type.body
                is NoticeMessageType -> IndexedMessageKind.NOTICE to type.body
                is EmoteMessageType -> IndexedMessageKind.EMOTE to type.body
                is ImageMessageType -> IndexedMessageKind.IMAGE to (type.caption ?: type.filename)
                is VideoMessageType -> IndexedMessageKind.VIDEO to (type.caption ?: type.filename)
                is VoiceMessageType -> IndexedMessageKind.VOICE to (type.caption ?: type.filename)
                is AudioMessageType -> IndexedMessageKind.AUDIO to (type.caption ?: type.filename)
                is FileMessageType -> IndexedMessageKind.FILE to (type.caption ?: type.filename)
                is LocationMessageType -> IndexedMessageKind.LOCATION to type.body
                else -> IndexedMessageKind.TEXT to content.body
            }
            is StickerContent -> IndexedMessageKind.STICKER to content.bestDescription
            is PollContent -> IndexedMessageKind.POLL to content.question
            else -> return@mapNotNull null
        }
        if (body.isBlank()) return@mapNotNull null
        val original = (event.senderProfile as? ProfileDetails.Ready)?.displayName
        SearchIndexFeeder.Item.Message(
            IndexedMessage(
                eventId = eventId,
                roomId = roomId,
                roomName = roomName,
                senderId = event.sender.value,
                senderName = senderName(event.sender.value, original),
                timestampMs = event.timestamp,
                kind = kind,
                body = body,
            )
        )
    }
}
