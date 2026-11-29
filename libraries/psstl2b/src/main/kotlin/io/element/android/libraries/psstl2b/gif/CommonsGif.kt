/*
 * PSST (R-2612, L2-13): GIF search through the psst server proxy (never directly to the provider) — port of iOS
 * PsstTools/Gif/CommonsGif.swift.
 *
 *   GET https://app.psst.pro/gif/search?q=<query>   Authorization: Bearer <Matrix access token>
 *       → the unmodified Wikimedia Commons API JSON, every https://upload.wikimedia.org/ URL rewritten to
 *         https://app.psst.pro/gif/media/
 *   GET https://app.psst.pro/gif/media/<path>       same header → the GIF bytes
 *
 * The phone only ever talks to the psst server: any media URL outside the proxy is rewritten (upload.wikimedia.org) or
 * dropped (anything else). The chosen GIF is sent as an encrypted `m.image` (image/gif) with the file name as `body`.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.gif

import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asArray
import io.element.android.libraries.psstl2b.common.asLong
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.common.asString
import io.element.android.libraries.psstl2b.schedule.DelayedEventsApi
import kotlinx.serialization.json.JsonObject

data class GifItem(
    val id: Long,
    /** "File:Dancing cat.gif" */
    val title: String,
    val mediaUrl: String,
    val thumbnailUrl: String,
    val width: Int,
    val height: Int,
    val size: Long,
    val mimeType: String = "image/gif",
    val thumbnailWidth: Int? = null,
    val thumbnailHeight: Int? = null,
    /** Plain text author (HTML stripped) and license short name from Commons `extmetadata`, if present. */
    val artist: String? = null,
    val license: String? = null,
) {
    /** The file name used as the readable `body` of the sent `m.image` ("Dancing cat.gif"). */
    val fileName: String
        get() {
            var name = if (title.startsWith("File:")) title.removePrefix("File:") else title
            name = name.replace("/", "_")
            if (!name.lowercase().endsWith(".gif")) name += ".gif"
            return name
        }

    /** "Wikimedia Commons · CC BY-SA 4.0 · Author" ([provider] is the localised provider name). */
    fun attribution(provider: String): String =
        (listOf(provider) + listOfNotNull(license, artist).filter { it.isNotEmpty() }).joinToString(" · ")
}

object CommonsGifApi {
    const val PROXY_BASE = "https://app.psst.pro/gif/"
    const val PROVIDER_MEDIA_PREFIX = "https://upload.wikimedia.org/"

    /** GIFs larger than this are not offered (slow on mobile data). */
    const val MAXIMUM_SIZE = 15L * 1024 * 1024

    fun mediaPrefix(base: String = PROXY_BASE): String = if (base.endsWith("/")) base + "media/" else "$base/media/"

    /** The search URL (null for an empty query). [offset] continues a result list (Commons `sroffset`, via the proxy). */
    fun searchUrl(query: String, offset: Int = 0, base: String = PROXY_BASE): String? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        val prefix = base.trimEnd('/')
        val offsetPart = if (offset > 0) "&offset=$offset" else ""
        return "$prefix/search?q=${DelayedEventsApi.queryValue(trimmed)}$offsetPart"
    }

    /** Whether bytes may be requested from [url] (only URLs on the proxy). */
    fun isProxyMediaUrl(url: String, base: String = PROXY_BASE): Boolean = url.startsWith(mediaPrefix(base))

    /** Proxy URLs pass, provider URLs are rewritten to the proxy, everything else is refused. */
    fun proxied(url: String?, base: String = PROXY_BASE): String? {
        url ?: return null
        val prefix = mediaPrefix(base)
        if (url.startsWith(prefix)) return url
        if (url.startsWith(PROVIDER_MEDIA_PREFIX)) return prefix + url.removePrefix(PROVIDER_MEDIA_PREFIX)
        return null
    }

    /** Parses the Commons API answer (formatversion 1 `pages` object or formatversion 2 array), in search order. */
    fun parseSearch(json: String?, base: String = PROXY_BASE): List<GifItem>? {
        val obj = PsstJson.obj(json) ?: return null
        val query = obj["query"].asObject() ?: return emptyList() // no results: Commons omits "query"
        val pagesElement = query["pages"]
        val pages: List<JsonObject> = pagesElement.asObject()?.values?.mapNotNull { it.asObject() }
            ?: pagesElement.asArray()?.mapNotNull { it.asObject() }
            ?: emptyList()
        val sorted = pages.sortedBy { it["index"].asLong() ?: Long.MAX_VALUE }
        return sorted.mapNotNull { page ->
            val info = page["imageinfo"].asArray()?.firstOrNull().asObject() ?: return@mapNotNull null
            val id = page["pageid"].asLong() ?: return@mapNotNull null
            val title = page["title"].asString() ?: return@mapNotNull null
            val mime = info["mime"].asString()?.takeIf { it == "image/gif" } ?: return@mapNotNull null
            val mediaUrl = proxied(info["url"].asString(), base) ?: return@mapNotNull null
            val size = info["size"].asLong() ?: 0L
            if (size > MAXIMUM_SIZE) return@mapNotNull null
            val metadata = info["extmetadata"].asObject()
            fun meta(key: String): String? = metadata?.get(key).asObject()?.get("value").asString()?.let(::plainText)?.takeIf { it.isNotEmpty() }
            GifItem(
                id = id,
                title = title,
                mediaUrl = mediaUrl,
                thumbnailUrl = proxied(info["thumburl"].asString(), base) ?: mediaUrl,
                width = info["width"].asLong()?.toInt() ?: 0,
                height = info["height"].asLong()?.toInt() ?: 0,
                size = size,
                mimeType = mime,
                thumbnailWidth = info["thumbwidth"].asLong()?.toInt(),
                thumbnailHeight = info["thumbheight"].asLong()?.toInt(),
                artist = meta("Artist"),
                license = meta("LicenseShortName"),
            )
        }
    }

    /** Strips HTML tags and decodes the common entities (Commons `Artist` is HTML). */
    fun plainText(html: String): String {
        var text = html.replace(Regex("<[^>]+>"), "")
        for ((entity, value) in listOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&nbsp;" to " ")) {
            text = text.replace(entity, value)
        }
        return text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
