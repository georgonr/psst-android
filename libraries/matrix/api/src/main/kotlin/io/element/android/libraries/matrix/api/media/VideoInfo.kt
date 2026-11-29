/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.api.media

import kotlin.time.Duration

data class VideoInfo(
    val duration: Duration?,
    val height: Long?,
    val width: Long?,
    val mimetype: String?,
    val size: Long?,
    val thumbnailInfo: ThumbnailInfo?,
    val thumbnailSource: MediaSource?,
    val blurhash: String?,
    /** PSST (R-2612, L2-06): MSC4546 `info.circle` — a round video message. Sending one also adds `eu.macet.psst.round_video`. */
    val circle: Boolean = false,
)
