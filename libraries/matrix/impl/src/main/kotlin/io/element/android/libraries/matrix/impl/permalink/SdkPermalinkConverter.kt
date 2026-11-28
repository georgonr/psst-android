/*
 * Copyright (c) 2026 psst.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.impl.permalink

import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import org.matrix.rustcomponents.sdk.MatrixId
import org.matrix.rustcomponents.sdk.parseMatrixEntityFrom

/**
 * PSST (D111): the Rust SDK only exposes room / event permalinks as matrix.to links (it picks the canonical alias or
 * the room id with the `via` servers). This turns such an SDK output into the psst.pro link before it reaches the
 * UI; the matrix.to string never leaves this function. Fails when the SDK output cannot be parsed, so that no
 * matrix.to link is shown as a fallback.
 */
internal fun sdkPermalinkToPsst(sdkPermalink: String): String {
    val entity = parseMatrixEntityFrom(sdkPermalink) ?: error("Cannot parse the SDK permalink")
    val via = entity.via
    return when (val id = entity.id) {
        is MatrixId.User -> PsstPermalinks.user(id.id)
        is MatrixId.Room -> PsstPermalinks.roomId(id.id, via)
        is MatrixId.RoomAlias -> PsstPermalinks.roomAlias(id.alias)
        is MatrixId.EventOnRoomId -> PsstPermalinks.event(id.roomId, id.eventId, via)
        is MatrixId.EventOnRoomAlias -> PsstPermalinks.event(id.alias, id.eventId)
    }
}
