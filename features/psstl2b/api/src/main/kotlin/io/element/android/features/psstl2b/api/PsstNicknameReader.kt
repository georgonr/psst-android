/*
 * PSST (R-2701): my custom names of people (L2-19) for places outside a session's screens — the notifications
 * (libraries/push). Reads only this device's local copy (the running session's store, else its encrypted file): never a
 * network call, so a notification is never delayed by it.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.api

import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.core.UserId

fun interface PsstNicknameReader {
    /** My custom name for [userId] in the account [sessionId], or null. */
    fun nickname(sessionId: SessionId, userId: UserId): String?

    companion object {
        val NONE = PsstNicknameReader { _, _ -> null }
    }
}
