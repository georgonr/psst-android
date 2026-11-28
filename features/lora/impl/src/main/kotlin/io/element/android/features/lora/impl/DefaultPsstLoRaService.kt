/*
 * PSST (D99): see PsstLoRaService.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import io.element.android.features.lora.api.PsstLoRaLinkStatus
import io.element.android.features.lora.api.PsstLoRaService
import io.element.android.libraries.psstmesh.LabIdentity
import io.element.android.libraries.psstmesh.LoRaCardMessage
import io.element.android.libraries.psstmesh.MeshNode
import io.element.android.libraries.psstmesh.PeerCard
import io.element.android.services.toolbox.api.strings.StringProvider
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

@ContributesBinding(AppScope::class)
@Inject
class DefaultPsstLoRaService(
    private val manager: LoRaManager,
    private val stringProvider: StringProvider,
) : PsstLoRaService {
    override val revision: StateFlow<Long> get() = manager.revision

    override fun onMatrixTextMessage(body: String, senderId: String, isOwn: Boolean, timestampMs: Long) {
        // cheap check first: the timeline factory calls this for every text message
        if (isOwn || !body.contains(PeerCard.PREFIX)) return
        val peer = manager.client.receivedMatrixMessage(body, senderId, isOwn = false, timestampMs = timestampMs)
        if (peer != null) Timber.i("PSST LoRa: linked $senderId with node ${MeshNode.userId(peer.card.nodeNum)} from a chat card")
    }

    override fun linkStatus(matrixUserId: String): PsstLoRaLinkStatus {
        val peer = manager.client.peer(matrixUserId)
        return PsstLoRaLinkStatus(
            linkedNode = peer?.card?.nodeNum?.let(MeshNode::userId),
            fingerprint = peer?.card?.publicKey?.let(LabIdentity::fingerprint),
            cardSentAtMs = manager.client.labState.cardsSentTo[matrixUserId],
        )
    }

    override fun cardMessageContent(myUserId: String, myDisplayName: String?): String? {
        manager.matrixUserId = myUserId
        if (!myDisplayName.isNullOrBlank()) manager.displayName = myDisplayName
        val card = manager.myCard() ?: return null
        val body = LoRaCardMessage.body(
            card = card,
            title = stringProvider.getString(R.string.screen_psst_lora_card_message_title),
            nodeAndKeyLine = stringProvider.getString(
                R.string.screen_psst_lora_card_message_node,
                MeshNode.userId(card.nodeNum),
                LabIdentity.fingerprint(card.publicKey),
            ),
            footer = stringProvider.getString(R.string.screen_psst_lora_card_message_footer),
        )
        return LoRaCardMessage.contentJson(card, body)
    }

    override fun markCardSent(matrixUserId: String) = manager.client.markCardSent(matrixUserId)
}
