/*
 * PSST (R-2612, L2-14): local message search — models, text normalisation (case + diacritics insensitive, Slovak),
 * query building and snippets. Port of iOS PsstTools/Search/SearchModels.swift (+ the SQL of MessageSearchIndex.swift,
 * here without FTS5: a folded word column matched by word prefix, which every SQLite / SQLCipher build supports).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.search

import java.text.Normalizer

enum class IndexedMessageKind(val raw: String) {
    TEXT("text"), NOTICE("notice"), EMOTE("emote"), IMAGE("image"), VIDEO("video"), AUDIO("audio"), VOICE("voice"),
    FILE("file"), LOCATION("location"), POLL("poll"), STICKER("sticker");

    companion object {
        fun of(raw: String?) = entries.firstOrNull { it.raw == raw } ?: TEXT
    }
}

/** The type filter offered in the search screen. */
enum class SearchCategory {
    ALL, PHOTOS, FILES, LINKS;

    val kinds: List<IndexedMessageKind>?
        get() = when (this) {
            ALL, LINKS -> null
            PHOTOS -> listOf(IndexedMessageKind.IMAGE, IndexedMessageKind.VIDEO, IndexedMessageKind.STICKER)
            FILES -> listOf(IndexedMessageKind.FILE, IndexedMessageKind.AUDIO)
        }
}

data class IndexedMessage(
    val eventId: String,
    val roomId: String,
    val roomName: String,
    val senderId: String,
    val senderName: String,
    val timestampMs: Long,
    val kind: IndexedMessageKind,
    /** The readable text (message body, or caption / file name of media). */
    val body: String,
) {
    val hasLink: Boolean get() = TextNormalizer.containsLink(body)
}

data class SearchFilter(val roomId: String? = null, val senderId: String? = null, val category: SearchCategory = SearchCategory.ALL) {
    val isEmpty: Boolean get() = roomId == null && senderId == null && category == SearchCategory.ALL
}

data class Snippet(val text: String, val highlights: List<IntRange>)

data class SearchHit(val message: IndexedMessage, val snippet: Snippet)

object TextNormalizer {
    private val marks = Regex("\\p{M}+")
    private val link = Regex("(?i)\\b(https?://|www\\.)\\S+")

    /** Lower case without diacritics: "Čakám na Ľuboša" → "cakam na lubosa". */
    fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(marks, "").lowercase(java.util.Locale.ROOT)

    /** The search words of a query, folded; punctuation separates words like in the index. */
    fun tokens(query: String): List<String> = words(fold(query))

    /** The folded words of a text (letters and digits). */
    fun words(folded: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < folded.length) {
            val cp = folded.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) {
                current.appendCodePoint(cp)
            } else if (current.isNotEmpty()) {
                result += current.toString()
                current.clear()
            }
            i += Character.charCount(cp)
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }

    /**
     * The indexed column: the folded words separated by single spaces, with a leading space, so that a word prefix
     * `tok` is the substring " tok" (SQL `norm LIKE '% tok%'`). Equivalent to the iOS FTS5 `"tok"*` per word.
     */
    fun indexColumn(body: String): String = " " + words(fold(body)).joinToString(" ")

    /** LIKE patterns, one per query word (max 12, as iOS); every word is required. null = no words. */
    fun likePatterns(query: String): List<String>? {
        val words = tokens(query).take(12)
        if (words.isEmpty()) return null
        return words.map { "% " + escapeLike(it) + "%" }
    }

    fun escapeLike(word: String): String = word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** Whether a folded index column matches the query (same rule as the SQL; used in tests and as a safety filter). */
    fun matchesIndex(indexColumn: String, query: String): Boolean {
        val words = tokens(query).take(12)
        if (words.isEmpty()) return false
        return words.all { indexColumn.contains(" $it") }
    }

    fun containsLink(text: String): Boolean = link.containsMatchIn(text)

    /** A short excerpt around the first matching word with every match highlighted (diacritics-insensitive). */
    fun snippet(body: String, query: String, radius: Int = 60): Snippet {
        val characters = body.replace("\n", " ").codePoints().toArray().map { String(Character.toChars(it)) }
        val foldedText = StringBuilder()
        val originOf = mutableListOf<Int>()
        characters.forEachIndexed { index, character ->
            val piece = fold(character)
            for (c in piece) {
                foldedText.append(c)
                originOf += index
            }
        }
        val folded = foldedText.toString()
        val matches = mutableListOf<IntRange>()
        for (token in tokens(query)) {
            if (token.isEmpty() || token.length > folded.length) continue
            var start = 0
            while (start + token.length <= folded.length) {
                if (folded.regionMatches(start, token, 0, token.length) &&
                    (start == 0 || !Character.isLetterOrDigit(folded[start - 1]))) {
                    val lower = originOf[start]
                    val upper = originOf[start + token.length - 1]
                    matches += lower..upper
                    start += token.length
                } else {
                    start++
                }
            }
        }
        val merged = merge(matches)
        val first = merged.firstOrNull()?.first ?: 0
        val from = maxOf(0, first - radius / 3)
        val to = minOf(characters.size, maxOf(from + radius, (merged.firstOrNull()?.last?.plus(1) ?: 0) + radius))
        var text = characters.subList(from, to).joinToString("")
        var offset = -from
        if (from > 0) {
            text = "…$text"
            offset += 1
        }
        if (to < characters.size) text += "…"
        val highlights = merged.filter { it.first >= from && it.last < to }.map { (it.first + offset)..(it.last + offset) }
        return Snippet(text, highlights)
    }

    private fun merge(ranges: List<IntRange>): List<IntRange> {
        val result = mutableListOf<IntRange>()
        for (range in ranges.sortedBy { it.first }) {
            val last = result.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                result[result.size - 1] = last.first..maxOf(last.last, range.last)
            } else {
                result += range
            }
        }
        return result
    }
}

/** The SQL query for a search (the index table `messages` with column `norm` = [TextNormalizer.indexColumn]). */
data class SearchSql(val sql: String, val args: List<Any>)

object SearchQueryBuilder {
    fun build(query: String, filter: SearchFilter, limit: Int, offset: Int): SearchSql? {
        val patterns = TextNormalizer.likePatterns(query)
        // Without words only a filtered listing makes sense ("all photos in this chat").
        if (patterns == null && filter.isEmpty) return null
        val conditions = mutableListOf<String>()
        val args = mutableListOf<Any>()
        patterns?.forEach {
            conditions += "norm LIKE ? ESCAPE '\\'"
            args += it
        }
        filter.roomId?.let {
            conditions += "room_id = ?"
            args += it
        }
        filter.senderId?.let {
            conditions += "sender_id = ?"
            args += it
        }
        filter.category.kinds?.let { kinds ->
            conditions += "kind IN (${kinds.joinToString(",") { "?" }})"
            args.addAll(kinds.map { it.raw })
        }
        if (filter.category == SearchCategory.LINKS) conditions += "has_link = 1"
        var sql = "SELECT event_id, room_id, room_name, sender_id, sender_name, ts, kind, body FROM messages"
        if (conditions.isNotEmpty()) sql += " WHERE " + conditions.joinToString(" AND ")
        sql += " ORDER BY ts DESC LIMIT ? OFFSET ?"
        args += limit.toLong()
        args += offset.toLong()
        return SearchSql(sql, args)
    }
}
