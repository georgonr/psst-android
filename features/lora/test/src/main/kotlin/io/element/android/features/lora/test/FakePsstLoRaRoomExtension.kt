/*
 * PSST (LORA-CORE): fake LoRa room extension for tests of the features that use LoRa (timeline, composer).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.test

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.element.android.features.lora.api.PsstLoRaRoomExtension
import io.element.android.features.lora.api.PsstLoRaSendResult
import io.element.android.features.lora.api.PsstLoRaTimelineMessage
import kotlinx.coroutines.flow.MutableStateFlow

class FakePsstLoRaRoomExtension(
    var sendResult: PsstLoRaSendResult = PsstLoRaSendResult.NotHandled,
    var line: String? = null,
) : PsstLoRaRoomExtension {
    override val timelineMessages = MutableStateFlow<List<PsstLoRaTimelineMessage>>(emptyList())
    override val hasLink = MutableStateFlow(false)
    override val isLoRaOnly = MutableStateFlow(false)

    data class SeenEvent(val eventJson: String?, val senderId: String, val timestampMs: Long)

    val seenEvents = mutableListOf<SeenEvent>()
    val interceptedTexts = mutableListOf<String>()

    override suspend fun timelineLine(eventJson: String?, senderId: String, timestampMs: Long): String? {
        seenEvents += SeenEvent(eventJson, senderId, timestampMs)
        return line
    }

    override suspend fun interceptSend(text: String): PsstLoRaSendResult {
        interceptedTexts += text
        return sendResult
    }

    override fun resend(messageId: String) = Unit

    @Composable
    override fun ComposerBar(composerText: String, onSendViaLoRa: () -> Unit, modifier: Modifier) = Unit

    @Composable
    override fun Settings() = Unit

    @Composable
    override fun TimelineMessage(message: PsstLoRaTimelineMessage, modifier: Modifier) = Unit

    @Composable
    override fun InternetLabel(modifier: Modifier) = Unit
}
