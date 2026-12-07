/*
 * PSST (R-2701, F): the walkie-talkie ("Vysielačka") wire formats.
 *
 *   parent state  eu.macet.psst.ptt (group / channel, "")  on  {"enabled":true,"room_id":"!ptt:psst.pro","version":1}
 *                                                           off {"enabled":false,"version":1}
 *   PTT room      createRoom with creation_content.type eu.macet.psst.ptt, restricted to the parent's members, history
 *                 "joined", encrypted, state eu.macet.psst.ptt_room {"parent":"!g","version":1}, call member events at 0
 *   floor         eu.macet.psst.ptt_floor (timeline, encrypted)  {"action":"take","seq":7,"version":1} / "release"
 *   push rule     PUT /_matrix/client/v3/pushrules/global/room/<ptt>  {"actions":[]}
 *   wake          POST /_psst/ptt/wake  {"room_id":"!ptt…"}  (fire and forget)
 *
 * State events are not encrypted, so they carry only flags and IDs. Old clients (26.12) ignore the state and never
 * join the PTT room.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstptt

import io.element.android.libraries.psstl2a.PsstJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object PsstPttEventType {
    /** State of the parent room, and the create type of the PTT room. */
    const val PTT = "eu.macet.psst.ptt"
    const val PTT_ROOM_TYPE = "eu.macet.psst.ptt"

    /** State of the PTT room: which room it belongs to. */
    const val PTT_ROOM = "eu.macet.psst.ptt_room"

    /** Timeline event of the PTT room: take / release the floor. */
    const val FLOOR = "eu.macet.psst.ptt_floor"

    const val ROOM_CREATE = "m.room.create"
}

object PsstPttSpecs {
    const val VERSION = 1

    /** The PTT room's name (spec: always this, on every platform). */
    const val ROOM_NAME = "Vysielačka"

    /** Who may turn the walkie-talkie on and off (admins). */
    const val ADMIN_LEVEL = 50

    /** The `POST /createRoom` body of the PTT room of [parentRoomID] (spec R-2701 F, keys sorted). */
    fun createRoomBody(parentRoomID: String): JsonObject {
        val body = buildJsonObject {
            putJsonObject("creation_content") { put("type", PsstPttEventType.PTT_ROOM_TYPE) }
            putJsonArray("initial_state") {
                add(
                    stateEvent(
                        "m.room.join_rules",
                        buildJsonObject {
                            putJsonArray("allow") {
                                add(
                                    buildJsonObject {
                                        put("room_id", parentRoomID)
                                        put("type", "m.room_membership")
                                    }
                                )
                            }
                            put("join_rule", "restricted")
                        },
                    )
                )
                add(stateEvent("m.room.history_visibility", buildJsonObject { put("history_visibility", "joined") }))
                add(stateEvent("m.room.encryption", buildJsonObject { put("algorithm", "m.megolm.v1.aes-sha2") }))
                add(stateEvent(PsstPttEventType.PTT_ROOM, PsstPttRoomState(parentRoomID).content))
            }
            put("name", ROOM_NAME)
            putJsonObject("power_level_content_override") {
                putJsonObject("events") {
                    put("m.call.member", 0)
                    put("org.matrix.msc3401.call.member", 0)
                }
                put("events_default", 0)
                put("invite", 50)
                put("state_default", 50)
                // PSST (R-2701): no "users" — room version 12 rejects the creator in content.users.
            }
            put("preset", "private_chat")
            put("visibility", "private")
        }
        return PsstJson.sorted(body) as JsonObject
    }

    private fun stateEvent(type: String, content: JsonObject) = buildJsonObject {
        put("content", content)
        put("state_key", "")
        put("type", type)
    }

    /** `PUT /pushrules/global/room/<ptt>`: floor events never notify. */
    const val PUSH_RULE_JSON = """{"actions":[]}"""

    fun pushRulePath(pttRoomID: String): String = "/_matrix/client/v3/pushrules/global/room/" + urlEncode(pttRoomID)

    const val WAKE_PATH = "/_psst/ptt/wake"

    /** The body of `POST /_psst/ptt/wake`. */
    fun wakeBody(pttRoomID: String): String = PsstJson.string(buildJsonObject { put("room_id", pttRoomID) })

    /** Whether an `m.room.create` content is the one of a PTT room. */
    fun isPttRoomCreate(createContentJson: String?): Boolean =
        PsstJson.str(PsstJson.obj(createContentJson)?.get("type")) == PsstPttEventType.PTT_ROOM_TYPE

    private fun urlEncode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/** `eu.macet.psst.ptt` in the parent room. */
data class PsstPttState(
    val enabled: Boolean,
    val roomID: String?,
    val version: Int = PsstPttSpecs.VERSION,
) {
    /** "on" carries the room ID; "off" only the flag (the PTT room stays in place). */
    val content: JsonObject
        get() = buildJsonObject {
            put("enabled", enabled)
            if (enabled) roomID?.let { put("room_id", it) }
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    /** On, with a room to join. */
    val isUsable: Boolean get() = enabled && roomID != null

    companion object {
        fun on(roomID: String) = PsstPttState(enabled = true, roomID = roomID)
        val Off = PsstPttState(enabled = false, roomID = null)

        /** An empty content (removed) or junk is "off". Newer versions stay readable. */
        fun fromContent(content: JsonObject): PsstPttState? {
            val version = PsstJson.int(content["version"])?.takeIf { it >= 1 } ?: return null
            val roomID = PsstJson.str(content["room_id"])?.takeIf { it.startsWith("!") }
            return PsstPttState(enabled = PsstJson.bool(content["enabled"]) == true, roomID = roomID, version = version)
        }

        fun fromJson(json: String?): PsstPttState? = PsstJson.obj(json)?.let(::fromContent)
    }
}

/** `eu.macet.psst.ptt_room` in the PTT room. */
data class PsstPttRoomState(val parentRoomID: String, val version: Int = PsstPttSpecs.VERSION) {
    val content: JsonObject
        get() = buildJsonObject {
            put("parent", parentRoomID)
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        fun fromJson(json: String?): PsstPttRoomState? {
            val content = PsstJson.obj(json) ?: return null
            val parent = PsstJson.str(content["parent"])?.takeIf { it.startsWith("!") } ?: return null
            return PsstPttRoomState(parent, PsstJson.int(content["version"]) ?: PsstPttSpecs.VERSION)
        }
    }
}

enum class PsstPttFloorAction(val wire: String) {
    TAKE("take"),
    RELEASE("release"),
}

/** `eu.macet.psst.ptt_floor` timeline event content. */
data class PsstPttFloorEvent(
    val action: PsstPttFloorAction,
    val seq: Int,
    val version: Int = PsstPttSpecs.VERSION,
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("action", action.wire)
            put("seq", seq)
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        fun take(seq: Int) = PsstPttFloorEvent(PsstPttFloorAction.TAKE, seq)
        fun release(seq: Int) = PsstPttFloorEvent(PsstPttFloorAction.RELEASE, seq)

        fun fromJson(json: String?): PsstPttFloorEvent? {
            val content = PsstJson.obj(json) ?: return null
            val action = PsstJson.str(content["action"])?.let { wire -> PsstPttFloorAction.entries.firstOrNull { it.wire == wire } } ?: return null
            val seq = PsstJson.int(content["seq"]) ?: return null
            return PsstPttFloorEvent(action, seq, PsstJson.int(content["version"]) ?: PsstPttSpecs.VERSION)
        }
    }
}

/**
 * The Element Call widget URL of the walkie-talkie: the URL the call stack generates (same Element Call, same E2EE,
 * same foci) with the parameters of an audio-only session without any UI. Element Call lets explicit URL parameters
 * override the defaults of its `intent`.
 */
object PsstPttWidgetUrl {
    val OVERRIDES: List<Pair<String, String>> = listOf(
        "intent" to "join_existing_voice",
        "skipLobby" to "true",
        "preload" to "false",
        "header" to "none",
        "showControls" to "false",
        "hideScreensharing" to "true",
        "confineToRoom" to "true",
        "controlledAudioDevices" to "false",
        "returnToLobby" to "false",
        "autoLeave" to "false",
        "waitForCallPickup" to "false",
        "sendNotificationType" to "notification",
    )

    /** Sets [OVERRIDES] in the part of [url] that carries the widget parameters (the `#?` fragment, else the query). */
    fun adapt(url: String): String {
        val hashIndex = url.indexOf('#')
        val base = if (hashIndex >= 0) url.substring(0, hashIndex) else url
        val fragment = if (hashIndex >= 0) url.substring(hashIndex + 1) else null
        return if (fragment != null && (fragment.startsWith("?") || fragment.contains("widgetId="))) {
            val (path, params) = splitParams(fragment)
            "$base#$path?${override(params)}"
        } else {
            val queryIndex = base.indexOf('?')
            val path = if (queryIndex >= 0) base.substring(0, queryIndex) else base
            val params = if (queryIndex >= 0) base.substring(queryIndex + 1) else ""
            path + "?" + override(params) + (fragment?.let { "#$it" } ?: "")
        }
    }

    private fun splitParams(fragment: String): Pair<String, String> {
        val index = fragment.indexOf('?')
        return if (index >= 0) fragment.substring(0, index) to fragment.substring(index + 1) else "" to fragment
    }

    private fun override(params: String): String {
        val keys = OVERRIDES.map { it.first }.toSet()
        val kept = params.split('&').filter { it.isNotEmpty() && it.substringBefore('=') !in keys }
        return (kept + OVERRIDES.map { (key, value) -> "$key=$value" }).joinToString("&")
    }
}

/** Which rooms 27.01 never lists (room list, search, forward and share targets). */
object PsstPttRoomRules {
    /**
     * A joined room that may be a PTT room before its create type is checked: named [PsstPttSpecs.ROOM_NAME], not a DM,
     * not a space, restricted join rule. It stays hidden until the check says it is not one.
     */
    fun looksLikePttRoom(rawName: String?, isDm: Boolean, isSpace: Boolean, isRestricted: Boolean): Boolean =
        rawName == PsstPttSpecs.ROOM_NAME && !isDm && !isSpace && isRestricted
}
