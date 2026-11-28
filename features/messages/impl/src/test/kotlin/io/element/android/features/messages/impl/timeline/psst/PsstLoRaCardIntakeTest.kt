/*
 * PSST (D99): text / notice messages with a LoRa card are offered to LoRa (sender, own flag, timestamp); other
 * messages are not.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import com.google.common.truth.Truth.assertThat
import io.element.android.features.lora.test.FakePsstLoRaService
import io.element.android.features.messages.impl.fixtures.aTimelineItemContentFactory
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.timeline.item.event.NoticeMessageType
import io.element.android.libraries.matrix.test.A_SESSION_ID
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.timeline.aMessageContent
import io.element.android.libraries.matrix.test.timeline.anEventTimelineItem
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PsstLoRaCardIntakeTest {
    private val card = "🔗 psst: LoRa link\nMy LoRa node !ea251718.\npsstlab1:AeolFxhYaa_0UFSXMsuq7V5d\n(psst)"

    @Test
    fun `card messages are offered to LoRa with sender and time`() = runTest {
        val lora = FakePsstLoRaService()
        val factory = aTimelineItemContentFactory(matrixClient = FakeMatrixClient(sessionId = A_SESSION_ID), psstLoRaService = lora)
        val boris = UserId("@boris:psst.pro")
        factory.create(anEventTimelineItem(sender = boris, timestamp = 1234, content = aMessageContent(body = card)))
        factory.create(anEventTimelineItem(sender = boris, timestamp = 1235, content = aMessageContent(messageType = NoticeMessageType(card, null))))
        factory.create(anEventTimelineItem(sender = A_SESSION_ID, timestamp = 1236, content = aMessageContent(body = card)))
        factory.create(anEventTimelineItem(sender = boris, timestamp = 1237, content = aMessageContent(body = "hello")))
        assertThat(lora.matrixMessages).containsExactly(
            FakePsstLoRaService.MatrixMessage(card, boris.value, false, 1234),
            FakePsstLoRaService.MatrixMessage(card, boris.value, false, 1235),
            FakePsstLoRaService.MatrixMessage(card, A_SESSION_ID.value, true, 1236),
        ).inOrder()
    }
}
