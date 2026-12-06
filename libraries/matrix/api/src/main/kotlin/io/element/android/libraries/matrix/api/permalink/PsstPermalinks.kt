/*
 * Copyright (c) 2026 psst.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.api.permalink

/**
 * PSST (D111): the psst.pro permalink format, used instead of the Matrix-standard permalinks for every link the app creates or shows.
 *
 * | What           | Link                                                   |
 * |----------------|--------------------------------------------------------|
 * | user           | `https://psst.pro/u/@alice:psst.pro`                   |
 * | room by alias  | `https://psst.pro/r/%23general:psst.pro`               |
 * | room by id     | `https://psst.pro/r/!AbCd:psst.pro?via=psst.pro`       |
 * | event in room  | `https://psst.pro/r/!AbCd:psst.pro/$evtId?via=psst.pro` |
 * | community      | `https://psst.pro/c/!Space:psst.pro?via=psst.pro`      |
 *
 * Each identifier is one path segment, percent-encoded like JavaScript's `encodeURIComponent`, except that
 * `@ ! $ :` stay literal (so `#` becomes `%23`). `via` is only added to room-id links.
 *
 * PSST (R-2701): a community (Matrix space) link is `/c/<space ID or alias>?via=…` — `via` also for an alias, as in the
 * spec. [parse] reads `/c/` like `/r/` (same identifier rules); the room flow opens a space as the community preview, so a
 * `/r/` link to a space works the same way.
 *
 * [parse] also accepts the fragment form `https://psst.pro/r/#general:psst.pro[/$evt]` and the host `www.psst.pro`.
 * The other accepted inputs (old Matrix-standard links, matrix: URIs, app.psst.pro/#/room/…) are handled by [PermalinkParser].
 */
object PsstPermalinks {
    const val BASE_URL = "https://psst.pro"
    private val HOSTS = setOf("psst.pro", "www.psst.pro")

    // encodeURIComponent keeps A-Z a-z 0-9 - _ . ! ~ * ' ( ); psst also keeps @ $ : literal.
    private const val LITERAL_CHARS = "-_.!~*'()@$:"

    fun user(userId: String): String = "$BASE_URL/u/${encode(userId)}"

    fun roomAlias(roomAlias: String): String = "$BASE_URL/r/${encode(roomAlias)}"

    fun roomId(roomId: String, via: List<String> = emptyList()): String = "$BASE_URL/r/${encode(roomId)}${viaQuery(via)}"

    /** PSST (R-2701): link to a community (space). */
    fun community(spaceIdOrAlias: String, via: List<String> = listOf("psst.pro")): String =
        "$BASE_URL/c/${encode(spaceIdOrAlias)}${viaQuery(via)}"

    /**
     * Link to an event; [roomIdOrAlias] is a room id (`!…`, [via] is then appended) or an alias (`#…`, [via] is ignored).
     */
    fun event(roomIdOrAlias: String, eventId: String, via: List<String> = emptyList()): String {
        val query = if (roomIdOrAlias.startsWith("!")) viaQuery(via) else ""
        return "$BASE_URL/r/${encode(roomIdOrAlias)}/${encode(eventId)}$query"
    }

    sealed interface Link {
        data class User(val userId: String) : Link
        data class Room(
            val roomIdOrAlias: String,
            val eventId: String? = null,
            val via: List<String> = emptyList(),
        ) : Link
    }

    /** Whether [url] is a http(s) link on psst.pro / www.psst.pro (any path). */
    fun isPsstHost(url: String): Boolean = splitUrl(url) != null

    /**
     * Parses a psst.pro `/u/`, `/r/` or `/c/` link. Returns null when [url] is not one (other host, other path, malformed
     * identifier), so that the caller can fall back to the other permalink formats or to opening it in a browser.
     * The identifiers are only checked for their sigil here, [PermalinkParser] validates them fully.
     */
    fun parse(url: String): Link? {
        val parts = splitUrl(url) ?: return null
        val path = parts.path
        return when {
            path.startsWith("/u/") -> {
                val userId = decode(path.removePrefix("/u/").trimEnd('/'))
                userId.takeIf { it.length > 1 && it.startsWith("@") }?.let { Link.User(it) }
            }
            path == "/r" || path.startsWith("/r/") -> parseRoom(path.removePrefix("/r").removePrefix("/"), parts.query, parts.fragment)
            // PSST (R-2701): community links, opened like room links (a space shows as the community preview)
            path == "/c" || path.startsWith("/c/") -> parseRoom(path.removePrefix("/c").removePrefix("/"), parts.query, parts.fragment)
                ?.takeIf { (it as? Link.Room)?.eventId == null }
            else -> null
        }
    }

    private fun parseRoom(pathPart: String, query: String, fragment: String?): Link? {
        val segments: List<String>
        val via: List<String>
        if (pathPart.isEmpty()) {
            // Fragment form: https://psst.pro/r/#general:psst.pro[/$evt][?via=…], the fragment is the alias without '#'
            fragment ?: return null
            val fragmentPath = fragment.substringBefore('?')
            segments = fragmentPath.split('/').filter { it.isNotEmpty() }.map(::decode)
                .mapIndexed { index, segment -> if (index == 0 && !segment.startsWith("#") && !segment.startsWith("!")) "#$segment" else segment }
            via = viaParameters(query) + viaParameters(fragment.substringAfter('?', ""))
        } else {
            segments = pathPart.split('/').filter { it.isNotEmpty() }.map(::decode)
            via = viaParameters(query)
        }
        if (segments.isEmpty() || segments.size > 2) return null
        val roomIdOrAlias = segments[0]
        if (roomIdOrAlias.length < 2 || !(roomIdOrAlias.startsWith("!") || roomIdOrAlias.startsWith("#"))) return null
        val eventId = segments.getOrNull(1)
        if (eventId != null && (eventId.length < 2 || !eventId.startsWith("$"))) return null
        return Link.Room(roomIdOrAlias = roomIdOrAlias, eventId = eventId, via = via)
    }

    private class UrlParts(val path: String, val query: String, val fragment: String?)

    private fun splitUrl(url: String): UrlParts? {
        val trimmed = url.trim()
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme != "https" && scheme != "http") return null
        val rest = trimmed.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val host = rest.substring(0, authorityEnd).lowercase()
        if (host !in HOSTS) return null
        val afterAuthority = rest.substring(authorityEnd)
        val fragment = if ('#' in afterAuthority) afterAuthority.substringAfter('#') else null
        val beforeFragment = afterAuthority.substringBefore('#')
        return UrlParts(
            path = beforeFragment.substringBefore('?'),
            query = beforeFragment.substringAfter('?', ""),
            fragment = fragment,
        )
    }

    private fun viaParameters(query: String): List<String> {
        if (query.isEmpty()) return emptyList()
        return query.split('&').mapNotNull { parameter ->
            val key = parameter.substringBefore('=')
            val value = parameter.substringAfter('=', "")
            value.takeIf { key == "via" && it.isNotEmpty() }?.let(::decode)
        }
    }

    private fun viaQuery(via: List<String>): String {
        if (via.isEmpty()) return ""
        return via.joinToString(separator = "&", prefix = "?") { "via=${encode(it)}" }
    }

    /** Percent-encodes [value] like `encodeURIComponent`, keeping `@ ! $ :` literal. */
    fun encode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (code < 0x80 && (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in LITERAL_CHARS)) {
                append(char)
            } else {
                append('%')
                append(HEX_DIGITS[code shr 4])
                append(HEX_DIGITS[code and 0x0F])
            }
        }
    }

    /** Decodes `%XX` escapes (UTF-8). Invalid escapes are kept as they are; `+` is not a space here. */
    fun decode(value: String): String {
        if ('%' !in value) return value
        val bytes = java.io.ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            if (value[index] == '%' && index + 2 < value.length &&
                hexValue(value[index + 1]) >= 0 && hexValue(value[index + 2]) >= 0
            ) {
                bytes.write(hexValue(value[index + 1]) * 16 + hexValue(value[index + 2]))
                index += 3
            } else {
                val codePointLength = Character.charCount(value.codePointAt(index))
                val encoded = value.substring(index, index + codePointLength).toByteArray(Charsets.UTF_8)
                bytes.write(encoded, 0, encoded.size)
                index += codePointLength
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private fun hexValue(char: Char): Int = when (char) {
        in '0'..'9' -> char - '0'
        in 'a'..'f' -> char - 'a' + 10
        in 'A'..'F' -> char - 'A' + 10
        else -> -1
    }

    private const val HEX_DIGITS = "0123456789ABCDEF"
}
