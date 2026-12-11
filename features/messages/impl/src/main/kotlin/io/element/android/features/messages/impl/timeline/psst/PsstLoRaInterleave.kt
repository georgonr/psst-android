/*
 * PSST (LORA-CORE): LoRa messages of the room go into the timeline by time (SPEC §4, the preferred variant). The
 * timeline list is newest first; each LoRa message goes before (= below on screen) the first Matrix item that is not
 * newer than it. A group of collapsed events counts by its first (oldest) event. Day separators and read markers have no
 * time: a LoRa message stays on the newer side of them only when it is from the same day as its newer neighbour, so it
 * never lands above the separator of its own day. Messages older than everything loaded go to the top the same way.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import io.element.android.features.lora.api.PsstLoRaTimelineMessage
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.features.messages.impl.timeline.model.virtual.TimelineItemPsstLoRaModel
import io.element.android.libraries.matrix.api.core.UniqueId
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal fun interleavePsstLoRa(items: List<TimelineItem>, lora: List<PsstLoRaTimelineMessage>): List<TimelineItem> {
    if (lora.isEmpty()) return items
    val pending = ArrayDeque(lora.sortedByDescending { it.timestampMs })
    val out = ArrayList<TimelineItem>(items.size + lora.size)
    // Right after the newest-side neighbour when it is from the same day (above that neighbour on screen, below any day
    // separator or read marker in between), otherwise after them (= under the separator of the older day).
    fun place(m: PsstLoRaTimelineMessage) {
        val anchor = out.indexOfLast { it.psstTime() != null }
        val sameDay = anchor >= 0 && localDay(out[anchor].psstTime()!!) == localDay(m.timestampMs)
        if (sameDay) out.add(anchor + 1, m.toTimelineItem()) else out += m.toTimelineItem()
    }
    for (item in items) {
        val ts = item.psstSentTime()
        if (ts != null) {
            while (pending.isNotEmpty() && pending.first().timestampMs >= ts) place(pending.removeFirst())
        }
        out += item
    }
    while (pending.isNotEmpty()) place(pending.removeFirst())
    return out
}

private fun localDay(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

private fun TimelineItem.psstSentTime(): Long? = when (this) {
    is TimelineItem.Event -> sentTimeMillis.takeIf { it > 0 }
    is TimelineItem.GroupedEvents -> events.filter { it.sentTimeMillis > 0 }.minOfOrNull { it.sentTimeMillis }
    is TimelineItem.Virtual -> null
}

private fun TimelineItem.psstTime(): Long? =
    psstSentTime() ?: ((this as? TimelineItem.Virtual)?.model as? TimelineItemPsstLoRaModel)?.message?.timestampMs

private fun PsstLoRaTimelineMessage.toTimelineItem() = TimelineItem.Virtual(
    id = UniqueId("psst_lora_$id"),
    model = TimelineItemPsstLoRaModel(this),
)
