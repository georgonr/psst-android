/*
 * PSST (R-2612, L2-08): checklist message — port of psst-ios PsstContent Checklist/PsstChecklist + PsstChecklistAggregator.
 *
 * A checklist is an ordinary `m.room.message` with msgtype `m.text`, a readable `body` (+ HTML `formatted_body`) and
 * one extra top-level content field:
 *
 *   "eu.macet.psst.checklist": { "id": "…", "title": "…", "items": [{"id": "…", "text": "…"}], "allow_others_to_add": false }
 *
 * Ticks and additions are reactions (`m.reaction`, annotation) on the checklist event, keyed by readable text:
 *   "✅ <item text>"  — tick (toggle = send / redact the own reaction)
 *   "➕ <item text>"  — add an item (counted from the author always, from others only when allow_others_to_add)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Locale
import java.util.UUID

data class PsstChecklist(
    val id: String = newID(),
    val title: String,
    val items: List<Item>,
    val allowOthersToAdd: Boolean,
) {
    data class Item(val id: String, val text: String)

    /** Plain `body`: "📋 Title" (only when there is a title) followed by one "☐ item" line per item. */
    val body: String
        get() = buildList {
            if (title.isNotEmpty()) add("📋 $title")
            items.forEach { add("☐ " + it.text) }
        }.joinToString("\n")

    /** HTML `formatted_body`. */
    val formattedBody: String
        get() {
            val title = if (title.isNotEmpty()) "<p><strong>📋 ${escape(title)}</strong></p>" else ""
            return title + "<ul>" + items.joinToString("") { "<li>☐ ${escape(it.text)}</li>" } + "</ul>"
        }

    /** The `eu.macet.psst.checklist` object. */
    val checklistObject: JsonObject
        get() = buildJsonObject {
            put("allow_others_to_add", allowOthersToAdd)
            put("id", id)
            putJsonArray("items") {
                items.forEach { item ->
                    addJsonObject {
                        put("id", item.id)
                        put("text", item.text)
                    }
                }
            }
            put("title", title)
        }

    /** `{"eu.macet.psst.checklist": {...}}` — the extra top-level fields merged into the message content when sending. */
    val extraContentJson: String get() = PsstJson.string(buildJsonObject { put(CONTENT_KEY, checklistObject) })

    /** The full message content as sent. */
    val contentJsonObject: JsonObject
        get() = buildJsonObject {
            put("msgtype", "m.text")
            put("body", body)
            put("format", "org.matrix.custom.html")
            put("formatted_body", formattedBody)
            put(CONTENT_KEY, checklistObject)
        }

    val contentJson: String get() = PsstJson.string(contentJsonObject)

    companion object {
        const val CONTENT_KEY = "eu.macet.psst.checklist"
        const val TICK_PREFIX = "✅ "
        const val ADD_PREFIX = "➕ "
        const val MAX_ITEMS = 50
        const val MAX_ITEM_LENGTH = 100
        const val MAX_TITLE_LENGTH = 120

        /** Builds a checklist from user input: trims, drops empty and duplicate (case-insensitive) items, caps lengths. */
        @Suppress("LoopWithTooManyJumpStatements")
        fun make(title: String, itemTexts: List<String>, allowOthersToAdd: Boolean): PsstChecklist? {
            val seen = HashSet<String>()
            val items = ArrayList<Item>()
            for (raw in itemTexts) {
                val text = normalizedItemText(raw)
                if (text.isEmpty() || !seen.add(text.lowercase(Locale.ROOT))) continue
                items.add(Item(newID(), text))
                if (items.size == MAX_ITEMS) break
            }
            if (items.isEmpty()) return null
            return PsstChecklist(title = title.trim().prefixCodePoints(MAX_TITLE_LENGTH), items = items, allowOthersToAdd = allowOthersToAdd)
        }

        /** Single line, trimmed, at most [MAX_ITEM_LENGTH] characters (reaction keys must stay short and unambiguous). */
        fun normalizedItemText(raw: String): String = raw.singleLineKeepingEmpty().trimSpaces().prefixCodePoints(MAX_ITEM_LENGTH)

        fun newID(): String = UUID.randomUUID().toString().replace("-", "").take(12).lowercase(Locale.ROOT)

        fun tickKey(text: String): String = TICK_PREFIX + text

        fun addKey(text: String): String = ADD_PREFIX + text

        /** Cheap pre-check on a timeline body before the event JSON is parsed. */
        fun bodyMayBeChecklist(body: String): Boolean = body.contains("☐ ")

        internal fun escape(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** Reads the checklist from a timeline event's JSON (the whole event with `content`, or just the content). */
        fun decode(eventJson: String?): PsstChecklist? {
            val obj = PsstJson.obj(eventJson) ?: return null
            return decode(content = obj["content"] as? JsonObject ?: obj)
        }

        fun decode(content: JsonObject): PsstChecklist? {
            val raw = content[CONTENT_KEY] as? JsonObject ?: return null
            val id = PsstJson.str(raw["id"]) ?: return null
            val title = PsstJson.str(raw["title"]) ?: ""
            // Like Swift's Codable `try?`: one malformed item drops the whole list.
            val decodedItems = (raw["items"] as? JsonArray)?.let { array ->
                array.map { element ->
                    val item = element as? JsonObject ?: return@let null
                    Item(PsstJson.str(item["id"]) ?: return@let null, PsstJson.str(item["text"]) ?: return@let null)
                }
            }.orEmpty()
            val allow = (raw["allow_others_to_add"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.let {
                when (it) {
                    "true" -> true
                    "false" -> false
                    else -> null
                }
            } ?: false
            // Be strict about what we render: normalized, unique, bounded.
            val seen = HashSet<String>()
            val items = decodedItems.mapNotNull { item ->
                val text = normalizedItemText(item.text)
                if (text.isEmpty() || !seen.add(text.lowercase(Locale.ROOT))) null else Item(item.id, text)
            }.take(MAX_ITEMS)
            if (items.isEmpty()) return null
            return PsstChecklist(id = id, title = title.prefixCodePoints(MAX_TITLE_LENGTH), items = items, allowOthersToAdd = allow)
        }
    }
}

/** One aggregated reaction as the timeline delivers it (key + who/when). Dates are epoch milliseconds. */
data class PsstReaction(val key: String, val senders: List<Sender>) {
    data class Sender(val userID: String, val date: Long)
}

data class PsstChecklistState(
    val checklist: PsstChecklist,
    val authorID: String,
    val items: List<ItemState>,
    /** Reaction keys represented in the checklist itself; the app hides them from the normal reaction strip. */
    val consumedReactionKeys: Set<String>,
) {
    data class Tick(val userID: String, val date: Long)

    data class ItemState(
        val id: String,
        val text: String,
        /** Set for items added after creation (via a "➕ text" reaction). */
        val addedBy: String?,
        val addedAt: Long?,
        /** Oldest first. */
        val ticks: List<Tick>,
    ) {
        val isDone: Boolean get() = ticks.isNotEmpty()
        val tickKey: String get() = PsstChecklist.tickKey(text)
        val addKey: String get() = PsstChecklist.addKey(text)

        fun isTicked(userID: String): Boolean = ticks.any { it.userID == userID }
    }

    val doneCount: Int get() = items.count { it.isDone }

    fun canAdd(userID: String): Boolean = userID == authorID || checklist.allowOthersToAdd

    /** Whether [text] would be a new, valid item. */
    fun canAddItem(text: String): Boolean {
        val normalized = PsstChecklist.normalizedItemText(text)
        return normalized.isNotEmpty() && items.size < PsstChecklist.MAX_ITEMS &&
            items.none { it.text.lowercase(Locale.ROOT) == normalized.lowercase(Locale.ROOT) }
    }

    /** The reaction key the given user toggles to add [text], null when not allowed / invalid. */
    fun addReactionKey(text: String, userID: String): String? {
        if (!canAdd(userID) || !canAddItem(text)) return null
        return PsstChecklist.addKey(PsstChecklist.normalizedItemText(text))
    }
}

object PsstChecklistAggregator {
    private data class Addition(val text: String, val sender: PsstReaction.Sender, val key: String)

    @Suppress("LoopWithTooManyJumpStatements")
    fun aggregate(checklist: PsstChecklist, authorID: String, reactions: List<PsstReaction>): PsstChecklistState {
        val consumed = LinkedHashSet<String>()
        val texts = checklist.items.mapTo(HashSet()) { it.text.lowercase(Locale.ROOT) }

        // 1. additions, ordered by the earliest valid adder
        val additions = ArrayList<Addition>()
        for (reaction in reactions) {
            if (!reaction.key.startsWith(PsstChecklist.ADD_PREFIX)) continue
            val text = PsstChecklist.normalizedItemText(reaction.key.removePrefix(PsstChecklist.ADD_PREFIX))
            val first = reaction.senders
                .filter { it.userID == authorID || checklist.allowOthersToAdd }
                .minByOrNull { it.date }
            if (text.isEmpty() || first == null) continue
            consumed.add(reaction.key)
            additions.add(Addition(text, first, reaction.key))
        }
        additions.sortWith(compareBy<Addition> { it.sender.date }.thenBy { it.text })

        data class Raw(val id: String, val text: String, val addedBy: String?, val addedAt: Long?)
        val itemStates = checklist.items.mapTo(ArrayList()) { Raw(it.id, it.text, null, null) }
        for (addition in additions) {
            if (itemStates.size >= PsstChecklist.MAX_ITEMS) break
            if (!texts.add(addition.text.lowercase(Locale.ROOT))) continue // already an item: just consumed
            itemStates.add(Raw("add:" + addition.text, addition.text, addition.sender.userID, addition.sender.date))
        }

        // 2. ticks: "✅ text" matching an item (case-insensitive)
        val ticksByText = HashMap<String, MutableList<PsstChecklistState.Tick>>()
        val known = itemStates.mapTo(HashSet()) { it.text.lowercase(Locale.ROOT) }
        for (reaction in reactions) {
            if (!reaction.key.startsWith(PsstChecklist.TICK_PREFIX)) continue
            val text = PsstChecklist.normalizedItemText(reaction.key.removePrefix(PsstChecklist.TICK_PREFIX)).lowercase(Locale.ROOT)
            if (text !in known || reaction.senders.isEmpty()) continue
            consumed.add(reaction.key)
            ticksByText.getOrPut(text) { ArrayList() } += reaction.senders.map { PsstChecklistState.Tick(it.userID, it.date) }
        }

        val items = itemStates.map { item ->
            PsstChecklistState.ItemState(
                id = item.id,
                text = item.text,
                addedBy = item.addedBy,
                addedAt = item.addedAt,
                ticks = ticksByText[item.text.lowercase(Locale.ROOT)].orEmpty().sortedBy { it.date },
            )
        }
        return PsstChecklistState(checklist, authorID, items, consumed)
    }
}
