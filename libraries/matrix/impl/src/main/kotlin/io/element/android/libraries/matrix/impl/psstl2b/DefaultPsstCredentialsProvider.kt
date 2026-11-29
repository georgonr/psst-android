/*
 * PSST (R-2612): see PsstCredentialsProvider. Also: round videos that carry only the psst marker (no MSC4546 info.circle,
 * e.g. from web) are mapped to VideoInfo.circle so the timeline draws them round.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.impl.psstl2b

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.room.psst.PsstCredentials
import io.element.android.libraries.matrix.api.room.psst.PsstCredentialsProvider
import io.element.android.libraries.matrix.api.timeline.item.event.EventContent
import io.element.android.libraries.matrix.api.timeline.item.event.MessageContent
import io.element.android.libraries.matrix.api.timeline.item.event.VideoMessageType
import io.element.android.libraries.matrix.impl.RustMatrixClient
import org.json.JSONObject

@ContributesBinding(AppScope::class)
class DefaultPsstCredentialsProvider : PsstCredentialsProvider {
    override fun credentials(client: MatrixClient): PsstCredentials? {
        val rust = client as? RustMatrixClient ?: return null
        return runCatching {
            val session = rust.innerClient.session()
            PsstCredentials(homeserverUrl = session.homeserverUrl, accessToken = session.accessToken, userId = session.userId)
        }.getOrNull()
    }
}

/** PSST (R-2612, L2-06): `eu.macet.psst.round_video` or MSC4546 `info.circle` in the original event JSON. */
internal fun EventContent.withPsstRoundVideo(originalJson: () -> String?): EventContent {
    val message = this as? MessageContent ?: return this
    val video = message.type as? VideoMessageType ?: return this
    if (video.info?.circle == true) return this
    val isRound = runCatching {
        val event = JSONObject(originalJson() ?: return this)
        val content = event.optJSONObject("content") ?: event
        val info = content.optJSONObject("info")
        content.optBoolean("eu.macet.psst.round_video", false) ||
            info?.optBoolean("circle", false) == true ||
            info?.optBoolean("org.matrix.msc4546.circle", false) == true
    }.getOrDefault(false)
    if (!isRound) return this
    val info = video.info ?: return this
    return message.copy(type = video.copy(info = info.copy(circle = true)))
}
