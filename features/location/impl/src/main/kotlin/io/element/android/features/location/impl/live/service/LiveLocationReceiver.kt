/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.location.impl.live.service

import io.element.android.features.location.api.Location
import io.element.android.libraries.matrix.api.core.RoomId

interface LiveLocationReceiver {
    suspend fun onLocationUpdate(location: Location)
    suspend fun onUnrecoverableError()

    /** PSST (D97): rooms this receiver is sharing in (the notification opens the first one). */
    fun sharingRoomIds(): Set<RoomId> = emptySet()
}
