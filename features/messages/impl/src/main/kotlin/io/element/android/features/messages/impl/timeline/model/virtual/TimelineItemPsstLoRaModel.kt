/*
 * PSST (LORA-CORE): a LoRa message (stored on this phone, never on Matrix) interleaved by time into the room timeline.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.model.virtual

import io.element.android.features.lora.api.PsstLoRaTimelineMessage

data class TimelineItemPsstLoRaModel(
    val message: PsstLoRaTimelineMessage,
) : TimelineItemVirtualModel {
    override val type: String = "TimelineItemPsstLoRaModel"
}
