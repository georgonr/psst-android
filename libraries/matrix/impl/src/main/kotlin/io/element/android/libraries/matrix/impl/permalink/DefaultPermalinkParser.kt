/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.impl.permalink

import android.net.Uri
import androidx.core.net.toUri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.MatrixPatterns
import io.element.android.libraries.matrix.api.core.RoomAlias
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.permalink.MatrixToConverter
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import io.element.android.libraries.matrix.api.permalink.PermalinkParser
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import kotlinx.collections.immutable.toImmutableList
import org.matrix.rustcomponents.sdk.MatrixId
import org.matrix.rustcomponents.sdk.parseMatrixEntityFrom

/**
 * This class turns a uri to a [PermalinkData].
 * PSST (D111): psst.pro links (https://psst.pro/u/@alice:psst.pro, https://psst.pro/r/%23room:psst.pro, …)
 * element-based domains (e.g. https://app.element.io/#/user/@chagai95:matrix.org) permalinks
 * or matrix.to permalinks (e.g. https://matrix.to/#/@chagai95:matrix.org)
 * or client permalinks (e.g. <clientPermalinkBaseUrl>user/@chagai95:matrix.org)
 * or matrix: permalinks (e.g. matrix:u/chagai95:matrix.org)
 */
@ContributesBinding(AppScope::class)
class DefaultPermalinkParser(
    private val matrixToConverter: MatrixToConverter
) : PermalinkParser {
    /**
     * Turns a uri string to a [PermalinkData].
     * https://github.com/matrix-org/matrix-doc/blob/master/proposals/1704-matrix.to-permalinks.md
     */
    override fun parse(uriString: String): PermalinkData {
        // PSST (D111): psst.pro links (https://psst.pro/u/…, /r/…, also www.psst.pro and the /r/#alias fragment form)
        PsstPermalinks.parse(uriString)?.let { link ->
            return link.toPermalinkData() ?: PermalinkData.FallbackLink(uriString.toUri())
        }
        val uri = uriString.toUri()
        val matrixToUri = if (uri.scheme == "matrix") {
            // take matrix: URI as is to [parseMatrixEntityFrom]
            uri
        } else {
            // the client or element-based domain permalinks (e.g. https://app.element.io/#/user/@chagai95:matrix.org) don't have the
            // mxid in the first param (like matrix.to does - https://matrix.to/#/@chagai95:matrix.org) but rather in the second after /user/ so /user/mxid
            // so convert URI to matrix.to to simplify parsing process
            matrixToConverter.convert(uri) ?: return PermalinkData.FallbackLink(uri)
        }

        matrixToUri.userIdWithSlash()?.let { userId ->
            return PermalinkData.UserLink(userId = userId)
        }

        val result = runCatchingExceptions {
            parseMatrixEntityFrom(matrixToUri.toString())
        }.getOrNull()
        return if (result == null) {
            PermalinkData.FallbackLink(uri)
        } else {
            val viaParameters = result.via.toImmutableList()
            when (val id = result.id) {
                is MatrixId.User -> PermalinkData.UserLink(
                    userId = UserId(id.id),
                )
                is MatrixId.Room -> PermalinkData.RoomLink(
                    roomIdOrAlias = RoomId(id.id).toRoomIdOrAlias(),
                    viaParameters = viaParameters,
                )
                is MatrixId.RoomAlias -> PermalinkData.RoomLink(
                    roomIdOrAlias = RoomAlias(id.alias).toRoomIdOrAlias(),
                    viaParameters = viaParameters,
                )
                is MatrixId.EventOnRoomId -> PermalinkData.RoomLink(
                    roomIdOrAlias = RoomId(id.roomId).toRoomIdOrAlias(),
                    eventId = EventId(id.eventId),
                    viaParameters = viaParameters,
                )
                is MatrixId.EventOnRoomAlias -> PermalinkData.RoomLink(
                    roomIdOrAlias = RoomAlias(id.alias).toRoomIdOrAlias(),
                    eventId = EventId(id.eventId),
                    viaParameters = viaParameters,
                )
            }
        }
    }
}

/**
 * PSST (D111): maps a parsed psst.pro link to [PermalinkData], or null when an identifier is not valid.
 */
private fun PsstPermalinks.Link.toPermalinkData(): PermalinkData? = when (this) {
    is PsstPermalinks.Link.User -> userId.takeIf { MatrixPatterns.isUserId(it) }?.let { PermalinkData.UserLink(UserId(it)) }
    is PsstPermalinks.Link.Room -> {
        val roomIdOrAlias = when {
            MatrixPatterns.isRoomId(roomIdOrAlias) -> RoomId(roomIdOrAlias).toRoomIdOrAlias()
            MatrixPatterns.isRoomAlias(roomIdOrAlias) -> RoomAlias(roomIdOrAlias).toRoomIdOrAlias()
            else -> null
        }
        val eventIdIsValid = eventId == null || MatrixPatterns.isEventId(eventId)
        if (roomIdOrAlias == null || !eventIdIsValid) {
            null
        } else {
            PermalinkData.RoomLink(
                roomIdOrAlias = roomIdOrAlias,
                eventId = eventId?.let(::EventId),
                viaParameters = via.toImmutableList(),
            )
        }
    }
}

/**
 * A slash is allowed in the local part of a user id, but it also separates an identifier from an
 * event id in a permalink, so [parseMatrixEntityFrom] cannot tell the two apart. Only a user id can
 * start with an `@`, so recover it here rather than letting the ambiguity reach the SDK.
 */
private fun Uri.userIdWithSlash(): UserId? {
    val identifier = fragment
        ?.removePrefix("/")
        ?.substringBefore('?')
        ?: return null
    if (!identifier.startsWith("@") || !identifier.contains('/')) return null
    return identifier.takeIf { MatrixPatterns.isUserId(it) }?.let(::UserId)
}
