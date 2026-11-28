/*
 * PSST (D99): what the Matrix side of psst needs from LoRa.
 * - "Link with LoRa" in the details of a 1:1 chat sends this phone's LoRa card (X25519 public key + LoRa node +
 *   Matrix user) as an end-to-end encrypted m.text into the chat ([cardMessageContent]).
 * - Every text message of the timeline is offered to [onMatrixTextMessage]; a card is accepted only from its own
 *   sender and only if it is newer than the binding we have.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.api

import kotlinx.coroutines.flow.StateFlow

interface PsstLoRaService {
    /** Bumps on every change of the LoRa state (peers, cards sent, radio). */
    val revision: StateFlow<Long>

    /** Cheap: returns immediately when [body] carries no card. */
    fun onMatrixTextMessage(body: String, senderId: String, isOwn: Boolean, timestampMs: Long)

    fun linkStatus(matrixUserId: String): PsstLoRaLinkStatus

    /**
     * Content JSON of the m.room.message with this phone's card, or null when no radio was connected yet (the card
     * contains the LoRa node number).
     */
    fun cardMessageContent(myUserId: String, myDisplayName: String?): String?

    fun markCardSent(matrixUserId: String)
}

data class PsstLoRaLinkStatus(
    /** "!a1b2c3d4" of the linked contact, null = not linked. */
    val linkedNode: String?,
    val fingerprint: String?,
    /** When this phone's card was sent into the chat with the contact (epoch ms), null = never. */
    val cardSentAtMs: Long?,
)
