/*
 * PSST (LORA-CORE): order of LoRa messages among timeline items (newest first).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import com.google.common.truth.Truth.assertThat
import io.element.android.features.lora.api.PsstLoRaTimelineMessage
import io.element.android.features.messages.impl.timeline.aTimelineItemDaySeparator
import io.element.android.features.messages.impl.timeline.aTimelineItemEvent
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.features.messages.impl.timeline.model.virtual.TimelineItemPsstLoRaModel
import io.element.android.libraries.matrix.api.core.UniqueId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class PsstLoRaInterleaveTest {
    private fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun ev(name: String, ts: Long) = aTimelineItemEvent().copy(id = UniqueId(name), sentTimeMillis = ts)
    private fun sep(name: String) = aTimelineItemDaySeparator().copy(id = UniqueId(name))
    private fun lora(id: String, ts: Long) = PsstLoRaTimelineMessage(id, true, null, id, ts, null, null, null)
    private fun List<TimelineItem>.names() = map {
        val m = (it as? TimelineItem.Virtual)?.model
        if (m is TimelineItemPsstLoRaModel) m.message.id else it.identifier().value
    }

    @Test
    fun `a group counts by its first event, LoRa stays below the day separator`() {
        val group = TimelineItem.GroupedEvents(
            id = UniqueId("group"),
            events = persistentListOf(ev("g2", at(11, 18, 19)), ev("g1", at(11, 18, 8))),
            aggregatedReadReceipts = persistentListOf(),
        )
        val items = listOf(ev("test5", at(11, 18, 22)), group, sep("today"))
        val out = interleavePsstLoRa(items, listOf(lora("l1", at(11, 18, 14)), lora("l3", at(11, 18, 17))))
        assertThat(out.names()).containsExactly("test5", "l3", "l1", "group", "today").inOrder()
    }

    @Test
    fun `LoRa from today older than the newest event stays under today's separator`() {
        val items = listOf(ev("today1", at(11, 12, 0)), sep("sep11"), ev("yesterday1", at(10, 9, 0)), sep("sep10"))
        val out = interleavePsstLoRa(items, listOf(lora("lToday", at(11, 8, 0)), lora("lYesterday", at(10, 20, 0))))
        assertThat(out.names()).containsExactly("today1", "lToday", "sep11", "lYesterday", "yesterday1", "sep10").inOrder()
    }

    @Test
    fun `messages older than everything loaded go to the top, other days above the separator`() {
        val items = listOf(ev("e", at(11, 12, 0)), sep("sep11"))
        val out = interleavePsstLoRa(items, listOf(lora("sameDay", at(11, 7, 0)), lora("dayBefore", at(10, 7, 0))))
        assertThat(out.names()).containsExactly("e", "sameDay", "sep11", "dayBefore").inOrder()
    }
}
