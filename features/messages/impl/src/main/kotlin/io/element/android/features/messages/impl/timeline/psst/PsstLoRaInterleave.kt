/*
 * PSST (LORA-CORE): LoRa messages of the room go into the timeline by time (SPEC §4, the preferred variant). The
 * timeline list is newest first; each LoRa message is put right before (= below on screen) the first Matrix item that
 * is not newer than it. LoRa messages older than everything loaded go to the end (top) until more history is loaded.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import io.element.android.features.lora.api.PsstLoRaTimelineMessage
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.features.messages.impl.timeline.model.virtual.TimelineItemPsstLoRaModel
import io.element.android.libraries.matrix.api.core.UniqueId

internal fun interleavePsstLoRa(items: List<TimelineItem>, lora: List<PsstLoRaTimelineMessage>): List<TimelineItem> {
    if (lora.isEmpty()) return items
    val pending = ArrayDeque(lora.sortedByDescending { it.timestampMs })
    val out = ArrayList<TimelineItem>(items.size + lora.size)
    for (item in items) {
        val ts = item.psstSentTime()
        if (ts != null) {
            while (pending.isNotEmpty() && pending.first().timestampMs >= ts) out += pending.removeFirst().toTimelineItem()
        }
        out += item
    }
    while (pending.isNotEmpty()) out += pending.removeFirst().toTimelineItem()
    return out
}

private fun TimelineItem.psstSentTime(): Long? = when (this) {
    is TimelineItem.Event -> sentTimeMillis.takeIf { it > 0 }
    is TimelineItem.GroupedEvents -> events.maxOfOrNull { it.sentTimeMillis }?.takeIf { it > 0 }
    is TimelineItem.Virtual -> null
}

private fun PsstLoRaTimelineMessage.toTimelineItem() = TimelineItem.Virtual(
    id = UniqueId("psst_lora_$id"),
    model = TimelineItemPsstLoRaModel(this),
)
