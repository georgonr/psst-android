/*
 * PSST (R-2701-UX, A0): the walkie-talkie as its own feature — wire formats and pure logic.
 *
 *   marker     state eu.macet.psst.walkie ("") {"kind":"direct|group|community","version":1}, set in initial_state of
 *              the parent's createRoom; it only says "created as a walkie-talkie" (26.12 shows an ordinary encrypted chat)
 *   create     direct    {"initial_state":[encryption, marker],"invite":["@b"],"is_direct":true,
 *                         "preset":"trusted_private_chat","visibility":"private"}
 *              group     {"initial_state":[encryption, marker],"invite":[…],"name":"…","preset":"private_chat",
 *                         "visibility":"private"}
 *              community {"initial_state":[encryption, marker, join_rules restricted to the space, m.space.parent],
 *                         "name":"…","visibility":"private"} + m.space.child {"via":["psst.pro"]} in the space
 *              then the existing enable flow (PTT room + eu.macet.psst.ptt), retried on open when it failed
 *   list       every joined room (never a PTT room) whose eu.macet.psst.ptt is on, plus invites with the marker;
 *              sorted: connected here, then anyone connected, then last activity
 *
 * JSON compact with sorted keys (PsstJson.string), byte-compatible with iOS and web.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstptt

import io.element.android.libraries.psstl2a.PsstJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

object PsstWalkieEventType {
    /** State of a room created from the walkie-talkie screen. */
    const val WALKIE = "eu.macet.psst.walkie"
}

enum class PsstWalkieKind(val wire: String) {
    DIRECT("direct"),
    GROUP("group"),
    COMMUNITY("community");

    companion object {
        fun fromWire(wire: String?): PsstWalkieKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** `eu.macet.psst.walkie` content. An unknown kind (newer client) still marks a walkie room. */
data class PsstWalkieMarker(
    val kind: PsstWalkieKind?,
    val version: Int = PsstPttSpecs.VERSION,
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("kind", (kind ?: PsstWalkieKind.GROUP).wire)
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        fun of(kind: PsstWalkieKind) = PsstWalkieMarker(kind)

        /** null = not a marker (empty content = removed, junk, no version). */
        fun fromJson(json: String?): PsstWalkieMarker? {
            val content = PsstJson.obj(json) ?: return null
            val version = PsstJson.int(content["version"])?.takeIf { it >= 1 } ?: return null
            return PsstWalkieMarker(PsstWalkieKind.fromWire(PsstJson.str(content["kind"])), version)
        }
    }
}

object PsstWalkieSpecs {
    const val HOMESERVER = "psst.pro"

    /** `POST /createRoom` of a 1:1 walkie-talkie with [otherUserId] (add it to m.direct afterwards). */
    fun directBody(otherUserId: String): JsonObject = sortedBody {
        putJsonArray("initial_state") {
            add(encryption())
            add(marker(PsstWalkieKind.DIRECT))
        }
        putJsonArray("invite") { add(JsonPrimitive(otherUserId)) }
        put("is_direct", true)
        put("preset", "trusted_private_chat")
        put("visibility", "private")
    }

    /** `POST /createRoom` of a walkie-talkie room with several people ([name] is required in the UI). */
    fun groupBody(name: String, invite: List<String>): JsonObject = sortedBody {
        putJsonArray("initial_state") {
            add(encryption())
            add(marker(PsstWalkieKind.GROUP))
        }
        putJsonArray("invite") { invite.forEach { add(JsonPrimitive(it)) } }
        put("name", name)
        put("preset", "private_chat")
        put("visibility", "private")
    }

    /** `POST /createRoom` of a walkie-talkie room for the whole community [spaceId] (then [spaceChildContent] in the space). */
    fun communityBody(name: String, spaceId: String): JsonObject = sortedBody {
        putJsonArray("initial_state") {
            add(encryption())
            add(marker(PsstWalkieKind.COMMUNITY))
            add(
                stateEvent(
                    "m.room.join_rules",
                    "",
                    buildJsonObject {
                        putJsonArray("allow") {
                            add(
                                buildJsonObject {
                                    put("room_id", spaceId)
                                    put("type", "m.room_membership")
                                }
                            )
                        }
                        put("join_rule", "restricted")
                    },
                )
            )
            add(stateEvent("m.space.parent", spaceId, spaceParentContent()))
        }
        put("name", name)
        put("visibility", "private")
    }

    /** `m.space.parent` of the new room (state key = the space). */
    fun spaceParentContent(): JsonObject = buildJsonObject {
        put("canonical", true)
        putJsonArray("via") { add(JsonPrimitive(HOMESERVER)) }
    }

    /** `m.space.child` in the space (state key = the new room). */
    fun spaceChildContent(): JsonObject = buildJsonObject {
        putJsonArray("via") { add(JsonPrimitive(HOMESERVER)) }
    }

    private fun sortedBody(block: JsonObjectBuilder.() -> Unit): JsonObject =
        PsstJson.sorted(buildJsonObject(block)) as JsonObject

    private fun encryption() = stateEvent("m.room.encryption", "", buildJsonObject { put("algorithm", "m.megolm.v1.aes-sha2") })

    private fun marker(kind: PsstWalkieKind) = stateEvent(PsstWalkieEventType.WALKIE, "", PsstWalkieMarker.of(kind).content)

    private fun stateEvent(type: String, stateKey: String, content: JsonObject) = buildJsonObject {
        put("content", content)
        put("state_key", stateKey)
        put("type", type)
    }
}

/** What the Walkie-talkie list knows about one room. */
data class PsstWalkieListRoom(
    val roomId: String,
    val isPttRoom: Boolean,
    val isInvite: Boolean,
    val hasMarker: Boolean,
    /** `eu.macet.psst.ptt` of the room (null = never set / not known). */
    val ptt: PsstPttState?,
    val lastActivity: Long,
    /** This device is connected to the room's walkie-talkie. */
    val iAmConnected: Boolean = false,
    /** Users with a current MatrixRTC membership in the PTT room. */
    val connectedCount: Int = 0,
)

object PsstWalkieList {
    /**
     * A2 / A0.2: every joined room (never a PTT room) whose walkie-talkie is on, invites to rooms with the marker, and
     * — so a failed step 2 can be finished — joined rooms with the marker that were never set up.
     */
    fun isListed(room: PsstWalkieListRoom): Boolean = when {
        room.isPttRoom -> false
        room.isInvite -> room.hasMarker
        room.ptt?.enabled == true -> true
        room.hasMarker && room.ptt == null -> true
        else -> false
    }

    /** Connected here first, then rooms with anyone connected, then by last activity (newest first). */
    val ORDER: Comparator<PsstWalkieListRoom> = compareByDescending<PsstWalkieListRoom> { it.iAmConnected }
        .thenByDescending { it.connectedCount > 0 }
        .thenByDescending { it.lastActivity }
        .thenBy { it.roomId }

    fun build(rooms: List<PsstWalkieListRoom>): List<PsstWalkieListRoom> = rooms.filter(::isListed).sortedWith(ORDER)

    /** The marker without a usable `ptt`: the creator / an admin finishes the setup (step 2) when the room is opened. */
    fun needsSetup(hasMarker: Boolean, ptt: PsstPttState?): Boolean = hasMarker && ptt == null

    /**
     * A0.3: the existing 1:1 walkie room with [otherUserId] — joined or invited, marker kind direct, and the only other
     * member (joined or invited) is that user.
     */
    fun reusableDirect(candidates: List<PsstWalkieDirectCandidate>, otherUserId: String): String? =
        candidates.firstOrNull { it.kind == PsstWalkieKind.DIRECT && it.otherMembers == setOf(otherUserId) }?.roomId
}

/** A room that may be reused as the 1:1 walkie-talkie: [otherMembers] = joined or invited members except me. */
data class PsstWalkieDirectCandidate(
    val roomId: String,
    val kind: PsstWalkieKind?,
    val otherMembers: Set<String>,
)

/** The subtitle of a row: „Hovorí Ana“ wins over „Pripojení: …“, which wins over „Nikto nie je pripojený“. */
sealed interface PsstWalkieStatus {
    data class Speaking(val name: String) : PsstWalkieStatus
    data class Connected(val names: List<String>) : PsstWalkieStatus
    data object Nobody : PsstWalkieStatus

    /** I have not joined the PTT room: no live status, only „Pripojiť“. */
    data object Unknown : PsstWalkieStatus

    companion object {
        fun of(hasJoinedPttRoom: Boolean, connectedNames: List<String>, speaker: String?): PsstWalkieStatus = when {
            !hasJoinedPttRoom -> Unknown
            speaker != null -> Speaking(speaker)
            connectedNames.isNotEmpty() -> Connected(connectedNames)
            else -> Nobody
        }
    }
}
