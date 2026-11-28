/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.api.permalink

import io.element.android.libraries.matrix.api.core.RoomAlias
import io.element.android.libraries.matrix.api.core.UserId

/**
 * Builds the shareable links to a user or a room; see [PermalinkParser] for the other direction.
 * PSST (D111): the links are psst.pro links, see [PsstPermalinks].
 */
interface PermalinkBuilder {
    /**
     * Builds a permalink to a user, failing with [PermalinkBuilderError.InvalidData] when the id is malformed.
     *
     * @param userId the user to link to.
     */
    fun permalinkForUser(userId: UserId): Result<String>

    /**
     * Builds a permalink to a room from its alias, failing with [PermalinkBuilderError.InvalidData] when the alias is malformed.
     *
     * @param roomAlias the room alias to link to.
     */
    fun permalinkForRoomAlias(roomAlias: RoomAlias): Result<String>

    /**
     * PSST (D111): the href of a user mention pill inserted into the rich-text (wysiwyg) composer. This is NOT a
     * shareable link and is never shown: the Rust wysiwyg composer only recognises Matrix-standard mention links
     * (and element-web `#/user/` links) as mentions, a psst.pro link would turn the pill into a plain link and drop
     * the intentional mention. It ends up only as the href of the mention in `formatted_body`.
     */
    fun richTextMentionLinkForUser(userId: UserId): Result<String>

    /** PSST (D111): like [richTextMentionLinkForUser], for a room alias mention. */
    fun richTextMentionLinkForRoomAlias(roomAlias: RoomAlias): Result<String>
}

sealed class PermalinkBuilderError : Throwable() {
    data object InvalidData : PermalinkBuilderError()
}
