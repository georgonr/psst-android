/*
 * PSST (R-2612, L2-10, L2-11, L2-12): folders, Saved messages and no-forwarding — port of psst-ios PsstOrganize
 * (Folders/PsstFolder, Saved/PsstSavedMessages, NoForward/PsstNoForward).
 *
 * Account data `eu.macet.psst.folders` (global, synced to all the user's devices; NOT end-to-end encrypted, so it
 * only ever holds folder names, rule flags and room IDs — never message content):
 *   {"version":1,"folders":[{"id":"6F0…","name":"Work","emoji":"💼",
 *     "include":{"room_ids":["!a:psst.pro"],"direct":false,"groups":true,"channels":false},
 *     "exclude":{"room_ids":["!b:psst.pro"],"read":false,"muted":true}}]}
 * The array order is the tab order. Unknown keys are ignored when reading; a document with a newer `version` is shown
 * but never overwritten (read-only).
 *
 * Account data `eu.macet.psst.saved_messages` = {"version":1,"room_id":"!…","created_ts":<ms>} (room ID only). The
 * room is a normal private room with the user as its only member, end-to-end encrypted from creation. Two devices that
 * both created one converge: the OLDEST `created_ts` wins, ties by the smaller room ID.
 *
 * Room state `eu.macet.psst.no_forward`, state key "", content {"enabled": true|false}: psst apps then hide forward,
 * copy, save media, share and "Save to Saved". A courtesy restriction only — other Matrix clients ignore it.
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
import kotlinx.serialization.json.putJsonObject
import java.util.Locale
import java.util.UUID

object PsstOrganizeEventType {
    const val FOLDERS = "eu.macet.psst.folders"
    const val SAVED_MESSAGES = "eu.macet.psst.saved_messages"
    const val NO_FORWARD = "eu.macet.psst.no_forward"

    /** Room state that marks a channel; only its presence is used here. */
    const val CHANNEL = "eu.macet.psst.channel"
}

// region Folders

data class PsstFolder(
    val id: String = UUID.randomUUID().toString().uppercase(Locale.ROOT),
    val name: String,
    val emoji: String? = null,
    /** Explicitly included chats (shown whatever the type rules say, unless also excluded). */
    val includedRoomIDs: List<String> = emptyList(),
    val includeDirect: Boolean = false,
    val includeGroups: Boolean = false,
    val includeChannels: Boolean = false,
    /** Explicitly excluded chats (always win). */
    val excludedRoomIDs: List<String> = emptyList(),
    /** "Exclude read" — only chats with unread messages are shown. */
    val excludeRead: Boolean = false,
    val excludeMuted: Boolean = false,
) {
    /** A folder must include something, otherwise it would always be empty. */
    val hasInclusionRule: Boolean get() = includeDirect || includeGroups || includeChannels || includedRoomIDs.isNotEmpty()

    val isValid: Boolean get() = name.isNotBlank() && hasInclusionRule

    val usesChannelRule: Boolean get() = includeChannels

    val title: String get() = if (!emoji.isNullOrEmpty()) "$emoji $name" else name

    /**
     * Whether the chat belongs into this folder.
     * 1. explicitly excluded → no; not joined (invites) → no;
     * 2. explicitly included or matching a type rule (DMs, groups, channels) → candidate;
     * 3. "exclude read" and "exclude muted" then apply to every candidate, also the explicitly included ones.
     */
    fun contains(chat: PsstChatInfo): Boolean {
        if (!chat.isJoined || chat.id in excludedRoomIDs) return false
        val typeMatch = when (chat.kind) {
            PsstChatInfo.Kind.DIRECT -> includeDirect
            PsstChatInfo.Kind.GROUP -> includeGroups
            PsstChatInfo.Kind.CHANNEL -> includeChannels
            PsstChatInfo.Kind.SAVED -> false
        }
        if (!typeMatch && chat.id !in includedRoomIDs) return false
        if (excludeRead && !chat.isUnread) return false
        if (excludeMuted && chat.isMuted) return false
        return true
    }

    fun roomIDs(chats: List<PsstChatInfo>): Set<String> = chats.filter { contains(it) }.mapTo(LinkedHashSet()) { it.id }
}

/** What the rules need to know about a chat (filled in by the app from the room list summaries). */
data class PsstChatInfo(
    val id: String,
    val name: String,
    val kind: Kind,
    val isUnread: Boolean = false,
    val isMuted: Boolean = false,
    val isJoined: Boolean = true,
) {
    enum class Kind {
        DIRECT,
        GROUP,
        CHANNEL,

        /** The personal "Saved" room — only shown in a folder when included explicitly. */
        SAVED,
    }
}

data class PsstFolderSet(
    val version: Int = CURRENT_VERSION,
    val folders: List<PsstFolder> = emptyList(),
) {
    /** Written by a newer app: shown, but not changed by this one. */
    val isReadOnly: Boolean get() = version > CURRENT_VERSION

    /** Canonical JSON (sorted keys) for the account data. */
    fun encoded(): String = PsstJson.string(
        buildJsonObject {
            put("version", maxOf(version, CURRENT_VERSION))
            putJsonArray("folders") {
                folders.forEach { folder ->
                    addJsonObject {
                        put("id", folder.id)
                        put("name", folder.name)
                        putJsonObject("include") {
                            putJsonArray("room_ids") { folder.includedRoomIDs.forEach { add(JsonPrimitive(it)) } }
                            put("direct", folder.includeDirect)
                            put("groups", folder.includeGroups)
                            put("channels", folder.includeChannels)
                        }
                        putJsonObject("exclude") {
                            putJsonArray("room_ids") { folder.excludedRoomIDs.forEach { add(JsonPrimitive(it)) } }
                            put("read", folder.excludeRead)
                            put("muted", folder.excludeMuted)
                        }
                        if (!folder.emoji.isNullOrEmpty()) put("emoji", folder.emoji)
                    }
                }
            }
        }
    )

    /** Replaces the folder with the same ID, or appends it (at most [MAXIMUM_FOLDER_COUNT]). */
    fun upsert(folder: PsstFolder): PsstFolderSet {
        val index = folders.indexOfFirst { it.id == folder.id }
        return when {
            index >= 0 -> copy(folders = folders.toMutableList().also { it[index] = folder })
            folders.size < MAXIMUM_FOLDER_COUNT -> copy(folders = folders + folder)
            else -> this
        }
    }

    fun delete(id: String): PsstFolderSet = copy(folders = folders.filter { it.id != id })

    /** Same semantics as SwiftUI's `onMove` (Array.move(fromOffsets:toOffset:)). */
    fun move(from: List<Int>, to: Int): PsstFolderSet {
        val source = from.filter { it in folders.indices }.distinct().sorted()
        val moving = source.map { folders[it] }
        val insertionIndex = to - source.count { it < to }
        val rest = folders.toMutableList()
        source.sortedDescending().forEach { rest.removeAt(it) }
        rest.addAll(insertionIndex.coerceIn(0, rest.size), moving)
        return copy(folders = rest)
    }

    /** Removes room IDs of rooms the user left. Only rooms known to be gone are removed. */
    fun prune(leftRoomIDs: Set<String>): PsstFolderSet {
        if (leftRoomIDs.isEmpty()) return this
        return copy(
            folders = folders.map { folder ->
                folder.copy(
                    includedRoomIDs = folder.includedRoomIDs.filter { it !in leftRoomIDs },
                    excludedRoomIDs = folder.excludedRoomIDs.filter { it !in leftRoomIDs },
                )
            }
        )
    }

    companion object {
        const val CURRENT_VERSION = 1
        const val MAXIMUM_FOLDER_COUNT = 20

        /** Null when [json] is not a JSON object or has no `folders` array (Swift throws notJSON / missingFolders). */
        @Suppress("LoopWithTooManyJumpStatements")
        fun decode(json: String?): PsstFolderSet? {
            val obj = PsstJson.obj(json) ?: return null
            val version = PsstJson.int(obj["version"]) ?: 1
            val rawFolders = obj["folders"] as? JsonArray ?: return null
            val seen = HashSet<String>()
            val folders = ArrayList<PsstFolder>()
            for (element in rawFolders) {
                val raw = element as? JsonObject ?: continue
                val id = PsstJson.str(raw["id"])?.takeIf { it.isNotEmpty() && it !in seen } ?: continue
                val name = PsstJson.str(raw["name"]) ?: continue
                seen.add(id)
                val include = raw["include"] as? JsonObject ?: JsonObject(emptyMap())
                val exclude = raw["exclude"] as? JsonObject ?: JsonObject(emptyMap())
                folders.add(
                    PsstFolder(
                        id = id,
                        name = name,
                        emoji = PsstJson.str(raw["emoji"])?.ifEmpty { null },
                        includedRoomIDs = roomIDs(include["room_ids"]),
                        includeDirect = PsstJson.bool(include["direct"]) ?: false,
                        includeGroups = PsstJson.bool(include["groups"]) ?: false,
                        includeChannels = PsstJson.bool(include["channels"]) ?: false,
                        excludedRoomIDs = roomIDs(exclude["room_ids"]),
                        excludeRead = PsstJson.bool(exclude["read"]) ?: false,
                        excludeMuted = PsstJson.bool(exclude["muted"]) ?: false,
                    )
                )
            }
            return PsstFolderSet(version, folders)
        }

        private fun roomIDs(value: kotlinx.serialization.json.JsonElement?): List<String> =
            PsstJson.stringsIn(value).filter { it.startsWith("!") }.distinct()
    }
}

// endregion

// region Saved messages

data class PsstSavedMessagesRecord(
    val roomID: String,
    /** Creation time (ms since 1970) as written by the creating device. */
    val createdTimestamp: Long,
    val version: Int = CURRENT_VERSION,
) {
    fun encoded(): String = PsstJson.string(
        buildJsonObject {
            put("version", maxOf(version, CURRENT_VERSION))
            put("room_id", roomID)
            put("created_ts", createdTimestamp)
        }
    )

    companion object {
        const val CURRENT_VERSION = 1

        fun decode(json: String?): PsstSavedMessagesRecord? {
            val obj = PsstJson.obj(json) ?: return null
            val roomID = PsstJson.str(obj["room_id"])?.takeIf { it.startsWith("!") } ?: return null
            return PsstSavedMessagesRecord(
                roomID = roomID,
                createdTimestamp = PsstJson.long(obj["created_ts"])?.coerceAtLeast(0) ?: 0,
                version = PsstJson.int(obj["version"]) ?: 1,
            )
        }

        /** Oldest creation wins, then the smaller room ID. A record without timestamp (0) counts as the oldest. */
        fun winner(lhs: PsstSavedMessagesRecord, rhs: PsstSavedMessagesRecord): PsstSavedMessagesRecord {
            if (lhs.createdTimestamp != rhs.createdTimestamp) {
                return if (lhs.createdTimestamp < rhs.createdTimestamp) lhs else rhs
            }
            return if (lhs.roomID <= rhs.roomID) lhs else rhs
        }
    }
}

/** What to do after reading the server's record, given the room this device created (if any). */
sealed interface PsstSavedMessagesResolution {
    /** Use this room; the account data is already right. */
    data class Use(val record: PsstSavedMessagesRecord) : PsstSavedMessagesResolution

    /** Use this room and write it to the account data. */
    data class UseAndWrite(val record: PsstSavedMessagesRecord) : PsstSavedMessagesResolution

    /** Nothing known yet: a room has to be created (only on an explicit user action). */
    data object Create : PsstSavedMessagesResolution

    val recordOrNull: PsstSavedMessagesRecord?
        get() = when (this) {
            is Use -> record
            is UseAndWrite -> record
            Create -> null
        }

    companion object {
        fun resolve(server: PsstSavedMessagesRecord?, createdHere: PsstSavedMessagesRecord?): PsstSavedMessagesResolution = when {
            server == null && createdHere == null -> Create
            createdHere == null -> Use(server!!)
            server == null -> UseAndWrite(createdHere)
            server.roomID == createdHere.roomID -> Use(server)
            PsstSavedMessagesRecord.winner(server, createdHere) == server -> Use(server)
            else -> UseAndWrite(createdHere)
        }
    }
}

/** Where a saved message came from. Goes into the (end-to-end encrypted) saved message itself. Date in epoch ms. */
data class PsstSavedMessageSource(
    val roomID: String,
    val roomName: String,
    val eventID: String?,
    val senderID: String,
    val senderName: String,
    val date: Long,
) {
    /** The sender shown in the attribution line (the ID when there is no name). */
    val displaySender: String get() = senderName.ifEmpty { senderID }

    /** Extra key in the saved event content (inside the encrypted payload). */
    val metadata: JsonObject
        get() = buildJsonObject {
            put("room_id", roomID)
            put("sender", senderID)
            put("origin_server_ts", date.coerceAtLeast(0))
            eventID?.let { put("event_id", it) }
        }
}

object PsstSavedMessageContent {
    /** Key added to everything psst puts into the saved room. */
    const val SOURCE_KEY = "eu.macet.psst.saved_from"

    /**
     * A text message saved as a quote: `m.text` with a plain-text fallback body and an HTML blockquote, followed by
     * the attribution line. [attribution] is the localized org_saved_attribution ("Sender · Room · date").
     */
    fun quote(text: String, source: PsstSavedMessageSource, attribution: String): JsonObject {
        val lines = text.split("\n")
        val quotedBody = lines.joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }
        val html = "<blockquote>" + lines.joinToString("<br>") { PsstChecklist.escape(it) } + "</blockquote>" +
            "<p>— " + PsstChecklist.escape(attribution) + "</p>"
        return buildJsonObject {
            put("msgtype", "m.text")
            put("body", "$quotedBody\n\n— $attribution")
            put("format", "org.matrix.custom.html")
            put("formatted_body", html)
            put(SOURCE_KEY, source.metadata)
        }
    }

    /** The notice sent right after a re-sent media message, saying where it came from. */
    fun mediaAttribution(source: PsstSavedMessageSource, attribution: String): JsonObject = buildJsonObject {
        put("msgtype", "m.notice")
        put("body", "↑ $attribution")
        put(SOURCE_KEY, source.metadata)
    }

    fun json(obj: JsonObject): String = PsstJson.string(obj)
}

// endregion

// region No forwarding

object PsstNoForwardContent {
    fun isEnabled(json: String?): Boolean = PsstJson.obj(json)?.let { isEnabled(it) } ?: false

    fun isEnabled(content: JsonObject): Boolean = PsstJson.bool(content["enabled"]) ?: false

    fun json(enabled: Boolean): String = if (enabled) """{"enabled":true}""" else """{"enabled":false}"""
}

/** The message actions a room with no-forwarding turned on takes away. */
enum class PsstRestrictedAction {
    FORWARD,
    COPY_TEXT,
    COPY_CAPTION,
    SAVE_MEDIA,
    SHARE_MEDIA,
    TRANSLATE,
    SAVE_TO_SAVED,
}

object PsstNoForwardPolicy {
    @Suppress("UNUSED_PARAMETER")
    fun isAllowed(action: PsstRestrictedAction, noForward: Boolean): Boolean = !noForward
}

// endregion
