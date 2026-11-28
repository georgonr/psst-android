/*
 * PSST (D99): fake PsstLoRaService for tests of the features that use LoRa (room details, timeline).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.test

import io.element.android.features.lora.api.PsstLoRaLinkStatus
import io.element.android.features.lora.api.PsstLoRaService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FakePsstLoRaService(
    var status: PsstLoRaLinkStatus = PsstLoRaLinkStatus(null, null, null),
    var cardContent: String? = null,
) : PsstLoRaService {
    private val _revision = MutableStateFlow(0L)
    override val revision: StateFlow<Long> = _revision

    data class MatrixMessage(val body: String, val senderId: String, val isOwn: Boolean, val timestampMs: Long)

    val matrixMessages = mutableListOf<MatrixMessage>()
    val cardsSent = mutableListOf<String>()

    override fun onMatrixTextMessage(body: String, senderId: String, isOwn: Boolean, timestampMs: Long) {
        matrixMessages += MatrixMessage(body, senderId, isOwn, timestampMs)
    }

    override fun linkStatus(matrixUserId: String): PsstLoRaLinkStatus = status

    override fun cardMessageContent(myUserId: String, myDisplayName: String?): String? = cardContent

    override fun markCardSent(matrixUserId: String) {
        cardsSent += matrixUserId
        _revision.value++
    }
}
