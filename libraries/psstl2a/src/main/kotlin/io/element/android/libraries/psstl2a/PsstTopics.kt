/*
 * PSST (R-2612, L2-04): topics (Témy) — port of psst-ios PsstRooms TopicCodec (+ the pure parts of TopicsModel).
 *
 * A group with `eu.macet.psst.topics` {"enabled":true} shows its topics as tabs. A topic is a thread: its root is an
 * m.room.message (m.text) with the readable body "📌 <title>" and `eu.macet.psst.topic` {"title","closed"}. Renaming
 * and closing by the topic's author are standard m.replace edits of the root (body "🔒 <title>" when closed). Admins
 * (who may send state) can close any topic: its root event ID is listed in `closed` of the `eu.macet.psst.topics`
 * state (IDs only, no titles). Replies are ordinary thread replies.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class PsstTopicsState(
    val enabled: Boolean,
    /** Topics closed by an admin (root event IDs). */
    val closed: List<String> = emptyList(),
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("enabled", enabled)
            if (closed.isNotEmpty()) putJsonArray("closed") { closed.forEach { add(JsonPrimitive(it)) } }
        }

    val json: String get() = PsstJson.string(content)

    fun settingClosed(isClosed: Boolean, rootEventID: String): PsstTopicsState {
        val list = closed.filter { it != rootEventID }
        return copy(closed = if (isClosed) list + rootEventID else list)
    }

    companion object {
        fun fromContent(content: JsonObject): PsstTopicsState = PsstTopicsState(
            enabled = PsstJson.bool(content["enabled"]) ?: false,
            closed = PsstJson.stringsIn(content["closed"]).filter { it.startsWith("$") },
        )

        /** Never null: a missing or unreadable state means "off". */
        fun fromJson(json: String?): PsstTopicsState = fromContent(PsstJson.obj(json) ?: JsonObject(emptyMap()))
    }
}

/** Timestamps are epoch milliseconds. */
data class PsstTopic(
    val rootEventID: String,
    val title: String,
    /** Closed by its author (edit of the root). */
    val closedByAuthor: Boolean = false,
    /** Closed by an admin (`closed` list of the topics state). */
    val closedByAdmin: Boolean = false,
    val senderID: String,
    val createdAt: Long,
    val replyCount: Int = 0,
    val lastActivity: Long = createdAt,
) {
    val isClosed: Boolean get() = closedByAuthor || closedByAdmin
}

data class PsstTopicFields(val title: String, val closed: Boolean)

object PsstTopicCodec {
    const val OPEN_PREFIX = "📌 "
    const val CLOSED_PREFIX = "🔒 "
    const val MAX_TITLE_LENGTH = 80

    fun normalizedTitle(title: String): String = title.singleLineDroppingEmpty().trimSpaces().prefixCodePoints(MAX_TITLE_LENGTH)

    fun body(title: String, closed: Boolean): String = (if (closed) CLOSED_PREFIX else OPEN_PREFIX) + title

    private fun topicObject(title: String, closed: Boolean) = buildJsonObject {
        put("title", title)
        put("closed", closed)
    }

    /** The root message of a new topic. */
    fun rootContent(title: String): JsonObject {
        val normalized = normalizedTitle(title)
        return buildJsonObject {
            put("msgtype", "m.text")
            put("body", body(normalized, false))
            put(PsstRoomsEventType.TOPIC_KEY, topicObject(normalized, false))
        }
    }

    /** An m.replace edit of the root: rename and/or close / reopen. */
    fun editContent(rootEventID: String, title: String, closed: Boolean): JsonObject {
        val normalized = normalizedTitle(title)
        return buildJsonObject {
            put("msgtype", "m.text")
            put("body", "* " + body(normalized, closed))
            putJsonObject("m.new_content") {
                put("msgtype", "m.text")
                put("body", body(normalized, closed))
                put(PsstRoomsEventType.TOPIC_KEY, topicObject(normalized, closed))
            }
            putJsonObject("m.relates_to") {
                put("rel_type", "m.replace")
                put("event_id", rootEventID)
            }
        }
    }

    /** Title and closed flag of a root message: from its latest edit if any, else from the original; null = no topic. */
    fun parse(originalEventJSON: String?, latestEditEventJSON: String?): PsstTopicFields? {
        val original = PsstJson.contentOfEvent(originalEventJSON) ?: return null
        val base = topicFields(original) ?: return null
        val newContent = PsstJson.contentOfEvent(latestEditEventJSON)?.get("m.new_content") as? JsonObject
        return newContent?.let(::topicFields) ?: base
    }

    fun topicFields(content: JsonObject): PsstTopicFields? {
        val topic = content[PsstRoomsEventType.TOPIC_KEY] as? JsonObject ?: return null
        val title = PsstJson.str(topic["title"]) ?: return null
        val normalized = normalizedTitle(title)
        if (normalized.isEmpty()) return null
        return PsstTopicFields(normalized, PsstJson.bool(topic["closed"]) ?: false)
    }
}

/** A topic root seen in the room timeline. */
data class PsstTopicObservation(
    val rootEventID: String,
    val senderID: String,
    val timestamp: Long,
    val title: String,
    val closed: Boolean,
    val replyCount: Int = 0,
    val latestReplyAt: Long? = null,
) {
    companion object {
        /** From a timeline item: original event JSON, latest edit JSON and the thread summary. */
        fun parse(
            rootEventID: String,
            senderID: String,
            timestamp: Long,
            originalEventJSON: String?,
            latestEditEventJSON: String?,
            replyCount: Int,
            latestReplyAt: Long?,
        ): PsstTopicObservation? {
            val fields = PsstTopicCodec.parse(originalEventJSON, latestEditEventJSON) ?: return null
            return PsstTopicObservation(rootEventID, senderID, timestamp, fields.title, fields.closed, replyCount, latestReplyAt)
        }
    }
}

object PsstTopicMerge {
    /**
     * Merges what the timeline shows now into the topics known before (cache): a topic stays a tab even after its
     * root scrolled out of the loaded timeline; newer observations win; admin-closed comes from the state.
     */
    fun merge(known: List<PsstTopic>, observed: List<PsstTopicObservation>, state: PsstTopicsState): List<PsstTopic> {
        val byID = LinkedHashMap<String, PsstTopic>()
        known.forEach { byID[it.rootEventID] = it }
        for (observation in observed) {
            val existing = byID[observation.rootEventID]
                ?: PsstTopic(observation.rootEventID, observation.title, senderID = observation.senderID, createdAt = observation.timestamp)
            byID[observation.rootEventID] = existing.copy(
                title = observation.title,
                closedByAuthor = observation.closed,
                senderID = observation.senderID,
                createdAt = observation.timestamp,
                replyCount = maxOf(observation.replyCount, 0),
                lastActivity = maxOf(observation.latestReplyAt ?: observation.timestamp, observation.timestamp),
            )
        }
        val closed = state.closed.toSet()
        return byID.values.map { it.copy(closedByAdmin = it.rootEventID in closed) }.sortedWith(tabOrder)
    }

    /** Open topics first, most recently active first; closed topics at the end. */
    val tabOrder: Comparator<PsstTopic> = compareBy<PsstTopic> { it.isClosed }
        .thenByDescending { it.lastActivity }
        .thenBy { it.rootEventID }
}

/** PSST (R-2701): one chip of the topic bar above a group's timeline. */
sealed interface PsstTopicTab {
    /** "Všetky / All": the whole group timeline (every topic's root with its thread summary and the other messages). */
    data object All : PsstTopicTab

    data class Topic(val topic: PsstTopic) : PsstTopicTab

    /** Shows / hides the closed topics. */
    data class ClosedToggle(val closedCount: Int, val showingClosed: Boolean) : PsstTopicTab

    data object New : PsstTopicTab
}

object PsstTopicTabs {
    /**
     * The chips in order, as iOS PsstTopicsBar: "All" first (the group timeline, selected while it is shown), the
     * topics in tab order (closed ones only when [showClosed]), the closed toggle when any is closed, "+".
     */
    fun tabs(topics: List<PsstTopic>, showClosed: Boolean): List<PsstTopicTab> = buildList {
        add(PsstTopicTab.All)
        topics.sortedWith(PsstTopicMerge.tabOrder).filter { showClosed || !it.isClosed }.forEach { add(PsstTopicTab.Topic(it)) }
        val closedCount = topics.count { it.isClosed }
        if (closedCount > 0) add(PsstTopicTab.ClosedToggle(closedCount, showClosed))
        add(PsstTopicTab.New)
    }

    /** "All" is the selected tab on the group timeline; a topic's own thread screen has no topic bar. */
    fun isSelected(tab: PsstTopicTab, threadRootEventID: String?): Boolean = when (tab) {
        PsstTopicTab.All -> threadRootEventID == null
        is PsstTopicTab.Topic -> tab.topic.rootEventID == threadRootEventID
        else -> false
    }
}
