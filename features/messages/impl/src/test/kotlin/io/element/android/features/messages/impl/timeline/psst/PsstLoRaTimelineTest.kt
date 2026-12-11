/*
 * PSST (LORA-CORE): psstCore card / channel events become a compact system line; LoRa messages are interleaved into
 * the (newest-first) timeline by time.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import com.google.common.truth.Truth.assertThat
import io.element.android.features.lora.api.PsstLoRaTimelineMessage
import io.element.android.features.lora.test.FakePsstLoRaRoomExtension
import io.element.android.features.messages.impl.fixtures.aTimelineItemContentFactory
import io.element.android.features.messages.impl.timeline.aTimelineItemEvent
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemStateEventContent
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemTextContent
import io.element.android.features.messages.impl.timeline.model.virtual.TimelineItemPsstLoRaModel
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.timeline.item.event.TimelineItemDebugInfoProvider
import io.element.android.libraries.matrix.test.timeline.aMessageContent
import io.element.android.libraries.matrix.test.timeline.aTimelineItemDebugInfo
import io.element.android.libraries.matrix.test.timeline.anEventTimelineItem
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PsstLoRaTimelineTest {
    private val boris = UserId("@boris:psst.pro")

    @Test
    fun `card event becomes a system line and is handed to LoRa with its JSON`() = runTest {
        val lora = FakePsstLoRaRoomExtension(line = "📡 LoRa contact linked")
        val factory = aTimelineItemContentFactory(psstLoRaRoomExtension = lora)
        val json = """{"content":{"body":"📡 psst LoRa (psstCore)","eu.macet.psst.meshcore_card":{"v":1}}}"""
        val content = factory.create(
            anEventTimelineItem(
                sender = boris,
                timestamp = 1234,
                content = aMessageContent(body = "📡 psst LoRa (psstCore)"),
                debugInfoProvider = TimelineItemDebugInfoProvider { aTimelineItemDebugInfo(originalJson = json) },
            )
        )
        assertThat(content).isEqualTo(TimelineItemStateEventContent(body = "📡 LoRa contact linked"))
        assertThat(lora.seenEvents).containsExactly(FakePsstLoRaRoomExtension.SeenEvent(json, boris.value, 1234))
    }

    @Test
    fun `ordinary text is not shown to LoRa`() = runTest {
        val lora = FakePsstLoRaRoomExtension(line = "x")
        val factory = aTimelineItemContentFactory(psstLoRaRoomExtension = lora)
        val content = factory.create(anEventTimelineItem(sender = boris, content = aMessageContent(body = "hello")))
        assertThat(content).isInstanceOf(TimelineItemTextContent::class.java)
        assertThat(lora.seenEvents).isEmpty()
    }

    @Test
    fun `a LoRa-looking body that LoRa does not accept stays a message`() = runTest {
        val lora = FakePsstLoRaRoomExtension(line = null)
        val factory = aTimelineItemContentFactory(psstLoRaRoomExtension = lora)
        val content = factory.create(anEventTimelineItem(sender = boris, content = aMessageContent(body = "📡 psst LoRa (psstCore)")))
        assertThat(content).isInstanceOf(TimelineItemTextContent::class.java)
        assertThat(lora.seenEvents).hasSize(1)
    }

    @Test
    fun `LoRa messages are interleaved newest first by time`() {
        val e300 = aTimelineItemEvent().copy(sentTimeMillis = 300)
        val e200 = aTimelineItemEvent().copy(sentTimeMillis = 200)
        val e100 = aTimelineItemEvent().copy(sentTimeMillis = 100)
        val out = interleavePsstLoRa(
            items = listOf(e300, e200, e100),
            lora = listOf(loRa("a", 250), loRa("b", 400), loRa("c", 50), loRa("d", 200)),
        )
        assertThat(out.map { it.label() }).containsExactly("b", 300L, "a", "d", 200L, 100L, "c").inOrder()
    }

    @Test
    fun `no LoRa messages leaves the list unchanged`() {
        val items = listOf(aTimelineItemEvent().copy(sentTimeMillis = 1))
        assertThat(interleavePsstLoRa(items, emptyList())).isSameInstanceAs(items)
    }

    private fun loRa(id: String, ts: Long) = PsstLoRaTimelineMessage(
        id = id,
        isMine = false,
        senderName = "B",
        text = "t",
        timestampMs = ts,
        status = null,
        snr = null,
        rssi = null,
    )

    private fun TimelineItem.label(): Any = when (this) {
        is TimelineItem.Event -> sentTimeMillis
        is TimelineItem.Virtual -> (model as TimelineItemPsstLoRaModel).message.id
        is TimelineItem.GroupedEvents -> "group"
    }
}
