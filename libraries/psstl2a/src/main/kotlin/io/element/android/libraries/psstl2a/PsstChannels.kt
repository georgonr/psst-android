/*
 * PSST (R-2612, L2-02, L2-03): channels — port of psst-ios PsstRooms EventTypes / ChannelCodec / ChannelModels.
 *
 * A psst channel is TWO end-to-end encrypted rooms:
 *   channel room     only admins/moderators post (events_default 50 — in an E2EE room every message, reaction and
 *                    thread reply is `m.room.encrypted`, so members can send nothing there at all)
 *   discussion room  members comment and react (events_default 0); join rule `restricted` to channel members
 * For every channel post that gets a comment or a reaction, an "anchor" m.room.message is posted (lazily, by the first
 * commenter or reactor) into the discussion room: a readable body (excerpt + psst.pro link of the post) and
 * `eu.macet.psst.channel_post` {room_id, event_id}. Comments are standard thread replies (m.thread) to the anchor,
 * reactions standard m.reaction annotations of the anchor.
 *
 *   state   eu.macet.psst.channel             (channel room)     {"version":1,"discussion_room":"!d…","via":["psst.pro"]}
 *   state   eu.macet.psst.channel_discussion  (discussion room)  {"version":1,"channel_room":"!c…","via":["psst.pro"]}
 *   content eu.macet.psst.channel_post        (anchor message in the discussion room) {"room_id":"!c…","event_id":"$p…"}
 *   state   eu.macet.psst.topics              (group)            {"enabled":true,"closed":["$root…"]}
 *   content eu.macet.psst.topic               (topic root message and its m.replace edits) {"title":"…","closed":false}
 * State events are not encrypted, so they carry only flags and IDs — never titles or texts.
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
import java.text.Normalizer
import java.util.Locale

object PsstRoomsEventType {
    const val ROOM_MESSAGE = "m.room.message"
    const val REACTION = "m.reaction"

    const val CHANNEL = "eu.macet.psst.channel"
    const val CHANNEL_DISCUSSION = "eu.macet.psst.channel_discussion"
    const val CHANNEL_POST_KEY = "eu.macet.psst.channel_post"

    const val TOPICS = "eu.macet.psst.topics"
    const val TOPIC_KEY = "eu.macet.psst.topic"
}

/** Text helpers for the readable fallback bodies. */
object PsstRoomsText {
    /** The first [limit] characters of a single-line version of [text], with an ellipsis when cut. */
    fun excerpt(text: String, limit: Int = 120): String {
        val singleLine = text.singleLineDroppingEmpty().trimSpaces()
        if (singleLine.codePointLength() <= limit) return singleLine
        return singleLine.prefixCodePoints(limit).trimSpaces() + "…"
    }

    /** The server part of a Matrix user ID (`@alice:psst.pro` → `psst.pro`). */
    fun serverName(userID: String): String? {
        val colon = userID.indexOf(':')
        if (colon < 0) return null
        return userID.substring(colon + 1).ifEmpty { null }
    }
}

// region State contents

data class PsstChannelState(
    val version: Int = CURRENT_VERSION,
    val discussionRoomID: String?,
    val via: List<String> = emptyList(),
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("version", version)
            discussionRoomID?.let { put("discussion_room", it) }
            if (via.isNotEmpty()) putJsonArray("via") { via.forEach { add(JsonPrimitive(it)) } }
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        const val CURRENT_VERSION = 1

        /** An empty content (state "removed") is not a channel. */
        fun fromContent(content: JsonObject): PsstChannelState? {
            val version = PsstJson.int(content["version"])?.takeIf { it >= 1 } ?: return null
            return PsstChannelState(
                version = version,
                discussionRoomID = PsstJson.str(content["discussion_room"])?.takeIf { it.startsWith("!") },
                via = PsstJson.stringArray(content["via"]).orEmpty(),
            )
        }

        fun fromJson(json: String?): PsstChannelState? = PsstJson.obj(json)?.let(::fromContent)
    }
}

data class PsstChannelDiscussionState(
    val version: Int = PsstChannelState.CURRENT_VERSION,
    val channelRoomID: String,
    val via: List<String> = emptyList(),
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("version", version)
            put("channel_room", channelRoomID)
            if (via.isNotEmpty()) putJsonArray("via") { via.forEach { add(JsonPrimitive(it)) } }
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        fun fromContent(content: JsonObject): PsstChannelDiscussionState? {
            val version = PsstJson.int(content["version"])?.takeIf { it >= 1 } ?: return null
            val channel = PsstJson.str(content["channel_room"])?.takeIf { it.startsWith("!") } ?: return null
            return PsstChannelDiscussionState(version, channel, PsstJson.stringArray(content["via"]).orEmpty())
        }

        fun fromJson(json: String?): PsstChannelDiscussionState? = PsstJson.obj(json)?.let(::fromContent)
    }
}

// endregion

// region Room creation

/** SDK-independent description of a room to create; the app maps it 1:1 onto the Rust SDK's CreateRoomParameters. */
data class PsstRoomCreationSpec(
    val name: String,
    val topic: String?,
    val preset: Preset,
    val joinRule: JoinRule,
    /** Matrix `history_visibility` — "shared". */
    val historyVisibility: String,
    /** Local part only (`#<local>:server`), null = no address. */
    val aliasLocalPart: String?,
    val powerLevels: PsstPowerLevelsSpec,
) {
    /** Always true: psst never creates unencrypted rooms (DECISIONS L2-01). */
    val isEncrypted: Boolean = true

    sealed interface JoinRule {
        data object PublicJoin : JoinRule
        data object Invite : JoinRule

        /** Only members of the given room may join (MSC3083 `restricted`). */
        data class Restricted(val roomID: String) : JoinRule
    }

    enum class Preset { PRIVATE_CHAT, PUBLIC_CHAT }
}

/** `m.room.power_levels` overrides (null = server default). Mirrors the Rust SDK PowerLevels. */
data class PsstPowerLevelsSpec(
    val usersDefault: Int? = null,
    val eventsDefault: Int? = null,
    val stateDefault: Int? = null,
    val ban: Int? = null,
    val kick: Int? = null,
    val redact: Int? = null,
    val invite: Int? = null,
    val events: Map<String, Int> = emptyMap(),
) {
    /** The level a user needs to send a message-like event of [type]. */
    fun levelToSend(type: String, defaultEventsLevel: Int = 0): Int = events[type] ?: eventsDefault ?: defaultEventsLevel
}

enum class PsstChannelAccess {
    /** Anyone with the psst.pro link can join (join rule `public`, not listed in the room directory). */
    PUBLIC_LINK,

    /** Only invited people can join. */
    INVITE_ONLY,
}

data class PsstChannelCreationRequest(
    val name: String,
    val topic: String = "",
    val access: PsstChannelAccess = PsstChannelAccess.PUBLIC_LINK,
    val aliasLocalPart: String = "",
    val creatorUserID: String,
    /**
     * PSST (R-2701): the community (space) the channel is created in. A private channel is then restricted to the
     * community's members instead of invite-only (the announcements channel too); a public one stays public.
     */
    val communitySpaceID: String? = null,
) {
    val serverName: String get() = PsstRoomsText.serverName(creatorUserID) ?: "psst.pro"

    val trimmedName: String get() = name.trim()

    /** Normalized alias local part: lowercased, null when empty. */
    val normalizedAlias: String? get() = aliasLocalPart.trim().lowercase(Locale.ROOT).ifEmpty { null }
}

enum class PsstChannelValidationError { MISSING_NAME, INVALID_ALIAS }

object PsstChannelSpecs {
    /** Power level a user needs to post in the channel room. */
    const val POSTER_LEVEL = 50

    private const val ALIAS_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789._=-"
    private const val SLUG_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
    private val marks = Regex("\\p{M}+")

    /** Matrix room alias local parts psst accepts: lower case letters, digits and `. _ = -`, at most 64 characters. */
    fun isValidAliasLocalPart(alias: String): Boolean {
        if (alias.isEmpty() || alias.codePointLength() > 64) return false
        return alias.all { it in ALIAS_CHARS }
    }

    /** A suggested alias local part for a channel name ("Novinky Bratislava" → "novinky-bratislava"). */
    fun suggestedAlias(name: String): String {
        val folded = Normalizer.normalize(name, Normalizer.Form.NFD).replace(marks, "").lowercase(Locale.ROOT)
        val result = StringBuilder()
        var lastWasDash = false
        for (char in folded) {
            if (char in SLUG_CHARS) {
                result.append(char)
                lastWasDash = false
            } else if (!lastWasDash && result.isNotEmpty()) {
                result.append('-')
                lastWasDash = true
            }
        }
        return result.toString().trimEnd('-').take(64)
    }

    fun validate(request: PsstChannelCreationRequest): List<PsstChannelValidationError> = buildList {
        if (request.trimmedName.isEmpty()) add(PsstChannelValidationError.MISSING_NAME)
        val alias = request.normalizedAlias
        if (alias != null && !isValidAliasLocalPart(alias)) add(PsstChannelValidationError.INVALID_ALIAS)
    }

    /** The channel room: E2EE, only level ≥ 50 can send anything message-like (incl. m.room.encrypted, m.reaction). */
    fun channelRoom(request: PsstChannelCreationRequest): PsstRoomCreationSpec {
        val isPublic = request.access == PsstChannelAccess.PUBLIC_LINK
        val topic = request.topic.trim()
        return PsstRoomCreationSpec(
            name = request.trimmedName,
            topic = topic.ifEmpty { null },
            preset = if (isPublic) PsstRoomCreationSpec.Preset.PUBLIC_CHAT else PsstRoomCreationSpec.Preset.PRIVATE_CHAT,
            joinRule = when {
                isPublic -> PsstRoomCreationSpec.JoinRule.PublicJoin
                request.communitySpaceID != null -> PsstRoomCreationSpec.JoinRule.Restricted(request.communitySpaceID)
                else -> PsstRoomCreationSpec.JoinRule.Invite
            },
            historyVisibility = "shared",
            aliasLocalPart = request.normalizedAlias,
            powerLevels = PsstPowerLevelsSpec(
                usersDefault = 0,
                eventsDefault = POSTER_LEVEL,
                stateDefault = 50,
                ban = 50,
                kick = 50,
                redact = 50,
                invite = if (isPublic) 0 else 50,
                events = mapOf(
                    "m.room.encrypted" to POSTER_LEVEL,
                    "m.room.message" to POSTER_LEVEL,
                    "m.reaction" to POSTER_LEVEL,
                    "m.call.member" to 100,
                    "org.matrix.msc3401.call.member" to 100,
                ),
            ),
        )
    }

    /**
     * The discussion room: E2EE, members comment and react, only channel members can join.
     * [name] / [topic] are the localized "<channel> – discussion" texts (channel_discussion_room_name/_topic).
     */
    @Suppress("UnusedParameter") // same signature as iOS, which formats name/topic from the request
    fun discussionRoom(request: PsstChannelCreationRequest, channelRoomID: String, name: String, topic: String): PsstRoomCreationSpec =
        PsstRoomCreationSpec(
            name = name,
            topic = topic,
            preset = PsstRoomCreationSpec.Preset.PRIVATE_CHAT,
            joinRule = PsstRoomCreationSpec.JoinRule.Restricted(channelRoomID),
            historyVisibility = "shared",
            aliasLocalPart = null,
            powerLevels = PsstPowerLevelsSpec(
                usersDefault = 0,
                eventsDefault = 0,
                stateDefault = 50,
                invite = 50,
                events = mapOf("m.call.member" to 100, "org.matrix.msc3401.call.member" to 100),
            ),
        )
}

// endregion

// region Discussion room events

data class PsstChannelPostRef(val roomID: String, val eventID: String) {
    val content: JsonObject
        get() = buildJsonObject {
            put("room_id", roomID)
            put("event_id", eventID)
        }

    companion object {
        fun fromMessageContent(content: JsonObject): PsstChannelPostRef? {
            val ref = content[PsstRoomsEventType.CHANNEL_POST_KEY] as? JsonObject ?: return null
            val roomID = PsstJson.str(ref["room_id"])?.takeIf { it.startsWith("!") } ?: return null
            val eventID = PsstJson.str(ref["event_id"])?.takeIf { it.startsWith("$") } ?: return null
            return PsstChannelPostRef(roomID, eventID)
        }
    }
}

object PsstChannelEvents {
    /**
     * The anchor message for a channel post in the discussion room (m.room.message, readable in every client).
     * [body] is the localized channel_anchor_body (channel name, [PsstRoomsText.excerpt] of the post, psst.pro event link).
     */
    fun anchorContent(postEventID: String, channelRoomID: String, body: String): JsonObject = buildJsonObject {
        put("msgtype", "m.text")
        put("body", body)
        put(PsstRoomsEventType.CHANNEL_POST_KEY, PsstChannelPostRef(channelRoomID, postEventID).content)
    }

    /** A comment: a standard thread reply to the anchor (with the reply fallback). */
    fun commentContent(body: String, anchorEventID: String, latestThreadEventID: String?): JsonObject = buildJsonObject {
        put("msgtype", "m.text")
        put("body", body)
        putJsonObject("m.relates_to") {
            put("rel_type", "m.thread")
            put("event_id", anchorEventID)
            put("is_falling_back", true)
            putJsonObject("m.in_reply_to") { put("event_id", latestThreadEventID ?: anchorEventID) }
        }
    }

    /** A reaction to the anchor (`m.reaction`). */
    fun reactionContent(key: String, anchorEventID: String): JsonObject = buildJsonObject {
        putJsonObject("m.relates_to") {
            put("rel_type", "m.annotation")
            put("event_id", anchorEventID)
            put("key", key)
        }
    }
}

// endregion

// region Models

/** A post in the channel room (any message-like event an admin sent). Timestamps are epoch milliseconds. */
data class PsstChannelPost(val eventID: String, val senderName: String, val body: String, val timestamp: Long)

data class PsstReactionCount(val key: String, val count: Int, val includesMe: Boolean)

/** An anchor message in the discussion room as seen in its timeline. */
data class PsstChannelAnchor(
    val eventID: String,
    val post: PsstChannelPostRef,
    val timestamp: Long,
    val replyCount: Int = 0,
    val reactions: List<PsstReactionCount> = emptyList(),
    val latestCommentSender: String? = null,
    val latestCommentBody: String? = null,
) {
    companion object {
        /** Reads an anchor from a discussion room message (the timeline item's original JSON). */
        fun parse(
            eventID: String,
            eventJSON: String?,
            timestamp: Long,
            replyCount: Int = 0,
            reactions: List<PsstReactionCount> = emptyList(),
        ): PsstChannelAnchor? {
            val content = PsstJson.contentOfEvent(eventJSON) ?: return null
            val ref = PsstChannelPostRef.fromMessageContent(content) ?: return null
            return PsstChannelAnchor(eventID, ref, timestamp, replyCount, reactions)
        }
    }
}

/** What psst shows under a channel post. */
data class PsstChannelPostSummary(
    /** The anchor that comments go to (null until someone comments or reacts). */
    val anchorEventID: String?,
    val commentCount: Int,
    val reactions: List<PsstReactionCount>,
    val latestCommentSender: String? = null,
    val latestCommentBody: String? = null,
) {
    companion object {
        val empty = PsstChannelPostSummary(anchorEventID = null, commentCount = 0, reactions = emptyList())
    }
}

object PsstChannelMerge {
    /**
     * One summary per channel post. When two people created an anchor for the same post at the same time, the
     * earliest anchor (then the smaller event ID) wins: comments and reactions are read from it and new ones go to it.
     */
    fun summaries(anchors: List<PsstChannelAnchor>, channelRoomID: String): Map<String, PsstChannelPostSummary> {
        val canonical = LinkedHashMap<String, PsstChannelAnchor>()
        for (anchor in anchors) {
            if (anchor.post.roomID != channelRoomID) continue
            val existing = canonical[anchor.post.eventID]
            if (existing == null || isEarlier(anchor, existing)) {
                canonical[anchor.post.eventID] = anchor
            }
        }
        return canonical.mapValues { (_, anchor) ->
            PsstChannelPostSummary(
                anchorEventID = anchor.eventID,
                commentCount = anchor.replyCount,
                reactions = sortedReactions(anchor.reactions),
                latestCommentSender = anchor.latestCommentSender,
                latestCommentBody = anchor.latestCommentBody,
            )
        }
    }

    private fun isEarlier(a: PsstChannelAnchor, b: PsstChannelAnchor): Boolean =
        if (a.timestamp != b.timestamp) a.timestamp < b.timestamp else a.eventID < b.eventID

    /** Most used first, then by key; reactions nobody holds any more are dropped. */
    fun sortedReactions(reactions: List<PsstReactionCount>): List<PsstReactionCount> =
        reactions.filter { it.count > 0 }.sortedWith(compareByDescending<PsstReactionCount> { it.count }.thenBy { it.key })

    /** Optimistic toggle of the own reaction [key] (PsstChannelCommentsViewModel.toggled on iOS). */
    fun toggled(reactions: List<PsstReactionCount>, key: String): List<PsstReactionCount> {
        val index = reactions.indexOfFirst { it.key == key }
        val result = if (index >= 0) {
            reactions.toMutableList().also {
                val reaction = it[index]
                it[index] = reaction.copy(count = reaction.count + if (reaction.includesMe) -1 else 1, includesMe = !reaction.includesMe)
            }
        } else {
            reactions + PsstReactionCount(key, 1, true)
        }
        return sortedReactions(result)
    }
}

/** A comment (thread reply to the anchor). */
data class PsstChannelComment(
    val id: String,
    val senderID: String,
    val senderName: String,
    val body: String,
    val timestamp: Long,
    val isOwn: Boolean,
    /** Still being sent (local echo). */
    val isPending: Boolean = false,
)

/** The comment thread of one anchor. */
data class PsstChannelThread(val comments: List<PsstChannelComment>, val reactions: List<PsstReactionCount>)

// endregion
