/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.firebase

import dev.zacsweers.metro.Inject
import io.element.android.libraries.pushproviders.api.PsstPttPushMarkers
import io.element.android.libraries.pushproviders.api.PushData

@Inject
class FirebasePushParser {
    fun parse(message: Map<String, String?>): PushData? {
        // PSST (A-PUSH): walkie-talkie wake / invite markers (psst_ptt / psst_ptt_invite, a JSON string through Sygnal);
        // such a push may come without an event ID (it is never resolved).
        val psstPtt = PsstPttPushMarkers.fromMap(message["event_id"], message)
        val pushDataFirebase = PushDataFirebase(
            eventId = message["event_id"] ?: psstPtt?.let { PsstPttPushMarkers.placeholderEventId(it.isInvite) },
            roomId = message["room_id"] ?: psstPtt?.roomId,
            unread = message["unread"]?.toIntOrNull(),
            clientSecret = message["cs"],
        )
        return pushDataFirebase.toPushData()?.copy(psstPtt = psstPtt)
    }
}
