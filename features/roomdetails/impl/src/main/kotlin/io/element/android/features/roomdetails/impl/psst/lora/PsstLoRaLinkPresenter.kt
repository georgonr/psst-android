/*
 * PSST (D99): "Link with LoRa" in the details of a 1:1 chat. Sends this phone's LoRa card (X25519 public key + LoRa
 * node + Matrix user) as an end-to-end encrypted m.text into the chat; the contact's psst picks it up from the
 * timeline and links us (and we link them when their card arrives). Only in encrypted DMs.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.roomdetails.impl.psst.lora

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Inject
import io.element.android.features.lora.api.PsstLoRaLinkStatus
import io.element.android.features.lora.api.PsstLoRaService
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.psst.PsstRoomSettingsService
import kotlinx.coroutines.launch

@Immutable
data class PsstLoRaLinkState(
    val status: PsstLoRaLinkStatus,
    val isSending: Boolean,
    val result: PsstLoRaLinkResult?,
    val eventSink: (PsstLoRaLinkEvent) -> Unit,
)

enum class PsstLoRaLinkResult { Sent, Failed, NoRadio, NotEncrypted }

sealed interface PsstLoRaLinkEvent {
    data object SendCard : PsstLoRaLinkEvent
    data object DismissResult : PsstLoRaLinkEvent
}

fun aPsstLoRaLinkState(
    status: PsstLoRaLinkStatus = PsstLoRaLinkStatus(null, null, null),
    result: PsstLoRaLinkResult? = null,
) = PsstLoRaLinkState(status = status, isSending = false, result = result, eventSink = {})

@Inject
class PsstLoRaLinkPresenter(
    private val room: JoinedRoom,
    private val matrixClient: MatrixClient,
    private val roomService: PsstRoomSettingsService,
    private val lora: PsstLoRaService,
) {
    /** [dmUserId] = the other member of a DM; null = not a DM (no LoRa row). */
    @Composable
    fun present(dmUserId: UserId?, isEncrypted: Boolean): PsstLoRaLinkState? {
        if (dmUserId == null) return null
        val scope = rememberCoroutineScope()
        val revision by lora.revision.collectAsState()
        val status = remember(revision, dmUserId) { lora.linkStatus(dmUserId.value) }
        var isSending by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf<PsstLoRaLinkResult?>(null) }
        val profile by matrixClient.userProfile.collectAsState()

        fun handle(event: PsstLoRaLinkEvent) {
            when (event) {
                PsstLoRaLinkEvent.DismissResult -> result = null
                PsstLoRaLinkEvent.SendCard -> {
                    if (isSending) return
                    if (!isEncrypted) {
                        result = PsstLoRaLinkResult.NotEncrypted
                        return
                    }
                    val content = lora.cardMessageContent(matrixClient.sessionId.value, profile.displayName)
                    if (content == null) {
                        result = PsstLoRaLinkResult.NoRadio
                        return
                    }
                    isSending = true
                    scope.launch {
                        roomService.sendRawMessage(room.roomId, content)
                            .onSuccess {
                                lora.markCardSent(dmUserId.value)
                                result = PsstLoRaLinkResult.Sent
                            }
                            .onFailure { result = PsstLoRaLinkResult.Failed }
                        isSending = false
                    }
                }
            }
        }

        return PsstLoRaLinkState(status = status, isSending = isSending, result = result, eventSink = ::handle)
    }
}
