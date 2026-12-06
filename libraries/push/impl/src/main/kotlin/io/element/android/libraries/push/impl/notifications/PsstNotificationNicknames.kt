/*
 * PSST (R-2701): notifications show my custom names of people (L2-19) — the sender of a message, call, poll or invite
 * (notification person, title, ticker, emote body) and the title of a 1:1 DM that has no explicit room name, as the
 * room list does (PsstNameResolver.roomName). The names come from the local copy only (PsstNicknameReader), so
 * resolving a push never waits for the network.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.push.impl.notifications

import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.notification.NotificationData

internal object PsstNotificationNicknames {
    fun apply(data: NotificationData, senderId: UserId?, nickname: (UserId) -> String?): NotificationData {
        senderId ?: return data
        val name = nickname(senderId)?.trim()?.takeIf { it.isNotEmpty() } ?: return data
        val original = data.getDisambiguatedDisplayName(senderId)
        // A DM's computed name is its partner's name (or ID); an explicit room name is kept.
        val roomName = data.roomDisplayName
        val isComputedDmName = data.isDm && (roomName.isNullOrBlank() || roomName == original || roomName == senderId.value)
        return data.copy(
            senderDisplayName = name,
            senderIsNameAmbiguous = false,
            roomDisplayName = if (isComputedDmName) name else roomName,
        )
    }
}
