/*
 * PSST (R-2612, L2-19): wire formats of the custom contact names — port of iOS PsstContacts/Model/PsstNicknameCodec.swift.
 *
 * 1. Account data `eu.macet.psst.private_store` (NOT end-to-end encrypted, the server can read it) holds only where the
 *    names are: {"version":1,"room_id":"!…:psst.pro","created_ts":<ms>}. No names, no user IDs.
 * 2. The names live in a private room with the user as its only member, encrypted from creation. Each change sends the
 *    whole map as one Megolm-encrypted `m.room.message`:
 *      {"msgtype":"m.notice","body":"psst: súkromné nastavenia (kontaktné mená) …",          ← neutral, never a name
 *       "eu.macet.psst.nicknames":{"version":1,
 *                                  "names":{"@u:psst.pro":{"name":"Janko","ts":<ms>},"@v:psst.pro":{"ts":<ms>}},
 *                                  "updated_ts":<ms>}}
 *    A plain string value ("@u:psst.pro":"Janko") is accepted too and gets `updated_ts` as its time.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.contacts

import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asBoolean
import io.element.android.libraries.psstl2b.common.asLong
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.common.asString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object PsstContactsEventType {
    /** Global account data: the private room's ID. */
    const val PRIVATE_STORE = "eu.macet.psst.private_store"

    /** The field in the encrypted m.room.message that carries the map. */
    const val NICKNAMES_FIELD = "eu.macet.psst.nicknames"
    const val ROOM_MESSAGE = "m.room.message"
}

data class PsstPrivateStoreRecord(val roomId: String, val createdTimestamp: Long) {
    /** The account data content: version, room ID and creation time — nothing else. */
    fun encoded(): String = PsstJson.stringify(
        PsstJson.obj("version" to CURRENT_VERSION, "room_id" to roomId, "created_ts" to createdTimestamp)
    )

    companion object {
        const val CURRENT_VERSION = 1

        fun decode(json: String?): PsstPrivateStoreRecord? {
            val obj = PsstJson.obj(json) ?: return null
            val roomId = obj["room_id"].asString()?.takeIf { it.startsWith("!") } ?: return null
            return PsstPrivateStoreRecord(roomId, obj["created_ts"].asLong() ?: 0L)
        }

        /** Two devices created a room at the same time: everyone keeps the oldest (then the smaller room ID). */
        fun winner(lhs: PsstPrivateStoreRecord, rhs: PsstPrivateStoreRecord): PsstPrivateStoreRecord {
            if (lhs.createdTimestamp != rhs.createdTimestamp) return if (lhs.createdTimestamp < rhs.createdTimestamp) lhs else rhs
            return if (lhs.roomId <= rhs.roomId) lhs else rhs
        }
    }
}

object PsstNicknameCodec {
    const val CURRENT_VERSION = 1

    /** The `m.room.message` content to send (encrypted by the room) for the given map. [noticeBody] never names anyone. */
    fun messageContentJson(map: PsstNicknameMap, noticeBody: String): String = PsstJson.stringify(
        JsonObject(
            mapOf(
                "msgtype" to JsonPrimitive("m.notice"),
                "body" to JsonPrimitive(noticeBody),
                PsstContactsEventType.NICKNAMES_FIELD to payload(map),
            )
        )
    )

    internal fun payload(map: PsstNicknameMap): JsonObject {
        val names = map.entries.mapValues { (_, entry) ->
            PsstJson.obj("ts" to entry.timestamp, "name" to entry.name)
        }
        return JsonObject(
            mapOf(
                "version" to JsonPrimitive(CURRENT_VERSION),
                "names" to JsonObject(names),
                "updated_ts" to JsonPrimitive(map.updatedTimestamp),
            )
        )
    }

    /**
     * The map in an event's `content` JSON, or in a whole event JSON (`{"type":…,"sender":…,"content":{…}}`, as the
     * timeline's original JSON). When [ownUserId] is given and the event names a sender, it must be that user: only the
     * user's own devices write the private room.
     */
    fun decode(json: String?, ownUserId: String? = null): PsstNicknameMap? {
        var obj = PsstJson.obj(json) ?: return null
        val content = obj["content"].asObject()
        if (content != null) {
            val sender = obj["sender"].asString()
            if (ownUserId != null && sender != null && sender != ownUserId) return null
            val type = obj["type"].asString()
            if (type != null && type != PsstContactsEventType.ROOM_MESSAGE) return null
            obj = content
        }
        return decodePayload(obj[PsstContactsEventType.NICKNAMES_FIELD].asObject())
    }

    internal fun decodePayload(payload: JsonObject?): PsstNicknameMap? {
        payload ?: return null
        val names = payload["names"].asObject() ?: return null
        val updated = payload["updated_ts"].asLong() ?: 0L
        val entries = mutableMapOf<String, PsstNicknameEntry>()
        for ((userId, value) in names) {
            val plain = value.asString()
            if (plain != null) {
                entries[userId] = PsstNicknameEntry(PsstNicknameValidation.normalized(plain), updated)
                continue
            }
            val entry = value.asObject() ?: continue
            entries[userId] = PsstNicknameEntry(
                name = entry["name"].asString()?.let(PsstNicknameValidation::normalized),
                timestamp = entry["ts"].asLong() ?: updated,
            )
        }
        return PsstNicknameMap(entries)
    }
}

/** Local copy (this device only, never sent anywhere). */
data class PsstNicknameLocalCopy(
    val map: PsstNicknameMap = PsstNicknameMap.EMPTY,
    /** Local edits not yet confirmed in the private room. */
    val needsPublish: Boolean = false,
    /** The last known private room (for hiding it from the room list before the account data synced). */
    val roomId: String? = null,
) {
    fun encoded(): String = PsstJson.stringify(
        JsonObject(
            buildMap {
                put("version", JsonPrimitive(1))
                put("map", PsstNicknameCodec.payload(map))
                put("needs_publish", JsonPrimitive(needsPublish))
                roomId?.let { put("room_id", JsonPrimitive(it)) }
            }
        )
    )

    companion object {
        fun decode(text: String?): PsstNicknameLocalCopy? {
            val obj = PsstJson.obj(text) ?: return null
            val payload = obj["map"].asObject() ?: return null
            return PsstNicknameLocalCopy(
                map = PsstNicknameCodec.decodePayload(payload) ?: PsstNicknameMap.EMPTY,
                needsPublish = obj["needs_publish"].asBoolean() ?: false,
                roomId = obj["room_id"].asString(),
            )
        }
    }
}
