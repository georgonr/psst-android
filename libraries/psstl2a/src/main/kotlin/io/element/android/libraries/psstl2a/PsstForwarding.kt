/*
 * PSST (R-2701, B3): forwarding a channel post with its source.
 *
 * The forwarded m.room.message keeps the original content (msgtype, body, media, …) and adds, inside the content (so
 * encrypted with the message):
 *   "eu.macet.psst.forwarded_from":{"event_id":"$p","room_id":"!c:psst.pro","via":["psst.pro"],"version":1}
 * For m.text / m.notice only, the body gets a readable footer (identical in every language, the dash is U+2014):
 *   "\n\n— <channel name>: https://psst.pro/r/<room>/<event>?via=psst.pro"
 * Media keep their body. Forwarding is still blocked by eu.macet.psst.no_forward {"enabled":true} (L2-12).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class PsstForwardedFrom(
    val eventID: String,
    val roomID: String,
    val via: List<String>,
    val version: Int = CURRENT_VERSION,
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("event_id", eventID)
            put("room_id", roomID)
            putJsonArray("via") { via.forEach { add(JsonPrimitive(it)) } }
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        const val CURRENT_VERSION = 1
        const val KEY = "eu.macet.psst.forwarded_from"

        /** The source in a message content, null when it has none (or a broken one). */
        fun fromMessageContent(content: JsonObject?): PsstForwardedFrom? {
            val obj = content?.get(KEY) as? JsonObject ?: return null
            val version = PsstJson.int(obj["version"])?.takeIf { it >= 1 } ?: return null
            val eventID = PsstJson.str(obj["event_id"])?.takeIf { it.startsWith("$") } ?: return null
            val roomID = PsstJson.str(obj["room_id"])?.takeIf { it.startsWith("!") } ?: return null
            return PsstForwardedFrom(eventID, roomID, PsstJson.stringsIn(obj["via"]), version)
        }
    }
}

object PsstForwarding {
    private val textTypes = setOf("m.text", "m.notice")

    /** Keys of the original content that belong to the original room only (relations, edit payloads). */
    private val dropped = setOf("m.relates_to", "m.new_content")

    fun footer(channelName: String, link: String): String = "\n\n— $channelName: $link"

    private val footerPattern = Regex("\n\n— (.+): https://(?:www\\.)?psst\\.pro/r/\\S+\\s*$")

    /** The channel name in a forwarded text's footer (when the receiver does not know the channel room). */
    fun channelNameFromFooter(body: String?): String? = body?.let { footerPattern.find(it)?.groupValues?.get(1) }

    /**
     * The content to send: [original] (the newest version of the post's content) with the source, and the footer for
     * text. [link] is the psst.pro link of the post (PsstPermalinks.event).
     */
    fun forwardedContent(original: JsonObject, from: PsstForwardedFrom, channelName: String, link: String): JsonObject {
        val result = LinkedHashMap(original.filterKeys { it !in dropped })
        if (PsstJson.str(original["msgtype"]) in textTypes) {
            val body = PsstJson.str(original["body"]).orEmpty()
            result["body"] = JsonPrimitive(body + footer(channelName, link))
        }
        result[PsstForwardedFrom.KEY] = from.content
        return PsstJson.sorted(JsonObject(result)) as JsonObject
    }

    /** The content of the post as it reads now: the latest edit's m.new_content when there is one. */
    fun currentContent(originalContent: JsonObject, latestEditContent: JsonObject?): JsonObject {
        val newContent = latestEditContent?.get("m.new_content") as? JsonObject ?: return originalContent
        // Media edits replace the caption only: keep the original's media keys and add the new text.
        return JsonObject(originalContent.filterKeys { it !in dropped } + newContent)
    }
}
