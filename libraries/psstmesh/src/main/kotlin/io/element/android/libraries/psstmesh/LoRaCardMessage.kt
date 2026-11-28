/*
 * PSST (D99): the psst (Matrix) message that "Link with LoRa" sends into an end-to-end encrypted 1:1 chat.
 * m.text with a human-readable body that contains the `psstlab1:` card (what the iOS app reads) and the same card in
 * the field "eu.macet.psst.lab.lora_card" (same name as on iOS).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object LoRaCardMessage {
    const val CARD_FIELD = "eu.macet.psst.lab.lora_card"

    /**
     * Body: [title] line, "[nodeLabel] !node, [keyLabel] fingerprint." line, the card, [footer] line.
     * Texts come from the (localised) UI.
     */
    fun body(card: PeerCard, title: String, nodeAndKeyLine: String, footer: String): String =
        "$title\n$nodeAndKeyLine\n${card.encoded}\n$footer"

    fun contentJson(card: PeerCard, body: String): String = buildJsonObject {
        put("msgtype", "m.text")
        put("body", body)
        put(CARD_FIELD, card.encoded)
    }.toString()
}
