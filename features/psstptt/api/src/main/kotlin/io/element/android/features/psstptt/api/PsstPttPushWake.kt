/*
 * PSST (A-PUSH): what the push path does with a walkie-talkie wake / invite push of the psst server (FCM and psst
 * push alike). The pushed event is never resolved: room_id is the PTT room and the event ID is a marker.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.api

import io.element.android.libraries.matrix.api.core.SessionId

/** App scope. */
interface PsstPttPushWake {
    /**
     * @param sessionId the account the push is for.
     * @param pushRoomId the room_id of the push (the PTT room).
     * @param markerRoomId the room_id of the "psst_ptt" / "psst_ptt_invite" object, if any.
     * @param sender who calls (user ID or name), if known.
     * @param isInvite "$psst_ptt_invite_…": somebody calls me on the walkie-talkie.
     */
    suspend fun onWake(sessionId: SessionId, pushRoomId: String, markerRoomId: String?, sender: String?, isInvite: Boolean)

    companion object {
        val None = object : PsstPttPushWake {
            override suspend fun onWake(sessionId: SessionId, pushRoomId: String, markerRoomId: String?, sender: String?, isInvite: Boolean) = Unit
        }
    }
}
