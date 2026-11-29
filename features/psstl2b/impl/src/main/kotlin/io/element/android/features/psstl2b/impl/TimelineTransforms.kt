/*
 * PSST (R-2612): what psst changes in a room's timeline items — the history before the "cleared" cutoff is hidden
 * (L2-18, HistoryCutoffFilter: day dividers and the read marker only where a visible event follows; no "loading older"
 * spinner once the cutoff is reached), and senders get my custom names (L2-19; mentions and room names never do).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl

import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.Timeline
import io.element.android.libraries.matrix.api.timeline.item.event.ProfileDetails
import io.element.android.libraries.matrix.api.timeline.item.virtual.VirtualTimelineItem
import io.element.android.libraries.psstl2b.contacts.PsstNicknameMap
import io.element.android.libraries.psstl2b.history.HistoryClearedMarker
import io.element.android.libraries.psstl2b.history.HistoryCutoffFilter
import io.element.android.libraries.psstl2b.history.HistoryTimelineEntry

object TimelineTransforms {
    /** The visible items and whether the loaded timeline already reaches the cutoff. */
    fun hideCleared(raw: List<MatrixTimelineItem>, marker: HistoryClearedMarker?): Pair<List<MatrixTimelineItem>, Boolean> {
        marker ?: return raw to false
        val entries = raw.map { item ->
            when (item) {
                is MatrixTimelineItem.Event -> HistoryTimelineEntry.Event(item.event.timestamp, item.event.eventId?.value)
                is MatrixTimelineItem.Virtual -> when (item.virtual) {
                    is VirtualTimelineItem.DayDivider -> HistoryTimelineEntry.DayDivider
                    VirtualTimelineItem.ReadMarker -> HistoryTimelineEntry.ReadMarker
                    else -> HistoryTimelineEntry.Other
                }
                MatrixTimelineItem.Other -> HistoryTimelineEntry.Other
            }
        }
        val reaches = HistoryCutoffFilter.reachesCutoff(entries, marker)
        val visible = HistoryCutoffFilter.visibleIndices(entries, marker).map { raw[it] }.filterNot { item ->
            reaches && item is MatrixTimelineItem.Virtual &&
                (item.virtual as? VirtualTimelineItem.LoadingIndicator)?.direction == Timeline.PaginationDirection.BACKWARDS
        }
        return visible to reaches
    }

    fun withNicknames(items: List<MatrixTimelineItem>, names: PsstNicknameMap, noteOriginal: (String, String) -> Unit = { _, _ -> }): List<MatrixTimelineItem> {
        if (names.names.isEmpty()) return items
        return items.map { item ->
            val event = (item as? MatrixTimelineItem.Event)?.event ?: return@map item
            val nickname = names.nickname(event.sender.value) ?: return@map item
            val newProfile = when (val profile = event.senderProfile) {
                is ProfileDetails.Ready -> {
                    profile.displayName?.takeIf { it.isNotEmpty() }?.let { noteOriginal(it, event.sender.value) }
                    profile.copy(displayName = nickname, displayNameAmbiguous = false)
                }
                else -> ProfileDetails.Ready(displayName = nickname, displayNameAmbiguous = false, avatarUrl = null, displayedStatus = null)
            }
            item.copy(event = event.copy(senderProfile = newProfile))
        }
    }
}
