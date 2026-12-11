/*
 * PSST (LORA-CORE): the two Matrix events psst rooms carry for LoRa (lora-work/SPEC.md §3, §5) — both m.room.message
 * m.notice with an extra key, sent only in encrypted rooms through the normal SDK send path:
 *
 *   {"msgtype":"m.notice","body":"📡 psst LoRa (psstCore)",
 *    "eu.macet.psst.meshcore_card":{"v":1,"pubkey":"<64 hex>","name":"<radio name>","user_id":"<sender mxid>"}}
 *   {"msgtype":"m.notice","body":"📡 psst LoRa kanál / channel: <name>",
 *    "eu.macet.psst.meshcore_channel":{"v":1,"name":"<name>","secret":"<32 hex>"}}
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

data class MeshCoreCard(val pubkeyHex: String, val name: String, val userId: String)

data class MeshCoreChannel(val name: String, val secretHex: String)

/** A card / channel event as found in a timeline (full event JSON). */
data class RoomEventInfo(val sender: String?, val originServerTs: Long?)

object PsstLoRaEvents {
    const val CARD_KEY = "eu.macet.psst.meshcore_card"
    const val CHANNEL_KEY = "eu.macet.psst.meshcore_channel"
    const val CARD_BODY = "📡 psst LoRa (psstCore)"
    const val CHANNEL_BODY_PREFIX = "📡 psst LoRa kanál / channel: "
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun cardContent(card: MeshCoreCard): String = buildJsonObject {
        put("msgtype", "m.notice")
        put("body", CARD_BODY)
        putJsonObject(CARD_KEY) {
            put("v", VERSION)
            put("pubkey", card.pubkeyHex.lowercase())
            put("name", card.name)
            put("user_id", card.userId)
        }
    }.toString()

    fun channelContent(channel: MeshCoreChannel): String = buildJsonObject {
        put("msgtype", "m.notice")
        put("body", CHANNEL_BODY_PREFIX + channel.name)
        putJsonObject(CHANNEL_KEY) {
            put("v", VERSION)
            put("name", channel.name)
            put("secret", channel.secretHex.lowercase())
        }
    }.toString()

    /** Cheap pre-check before parsing a whole event. */
    fun mayContainLoRaKey(eventJson: String?): Boolean = eventJson != null && (eventJson.contains(CARD_KEY) || eventJson.contains(CHANNEL_KEY))

    private fun parseObject(s: String?): JsonObject? = s?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }

    /** The `content` of a full event JSON, or the JSON itself when it is already a content object. */
    private fun contentOf(eventJson: String?): JsonObject? {
        val root = parseObject(eventJson) ?: return null
        return (root["content"] as? JsonObject) ?: root
    }

    fun eventInfo(eventJson: String?): RoomEventInfo {
        val root = parseObject(eventJson)
        return RoomEventInfo(
            sender = (root?.get("sender") as? JsonPrimitive)?.contentOrNull,
            originServerTs = (root?.get("origin_server_ts") as? JsonPrimitive)?.longOrNull,
        )
    }

    /** A structurally valid card (v 1, 64-hex key, user id), or null. The key is returned in lowercase. */
    fun parseCard(eventJson: String?): MeshCoreCard? {
        val obj = contentOf(eventJson)?.get(CARD_KEY) as? JsonObject ?: return null
        if ((obj["v"] as? JsonPrimitive)?.intOrNull != VERSION) return null
        val pubkey = (obj["pubkey"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: return null
        if (!Hex.isLowerHex(pubkey, 64)) return null
        val userId = (obj["user_id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return MeshCoreCard(pubkey, Utf8.truncate(name, PsstCoreProtocol.MAX_NAME_BYTES), userId)
    }

    /** A structurally valid channel share (v 1, 32-hex secret, a name), or null. */
    fun parseChannel(eventJson: String?): MeshCoreChannel? {
        val obj = contentOf(eventJson)?.get(CHANNEL_KEY) as? JsonObject ?: return null
        if ((obj["v"] as? JsonPrimitive)?.intOrNull != VERSION) return null
        val secret = (obj["secret"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: return null
        if (!Hex.isLowerHex(secret, 32)) return null
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return MeshCoreChannel(Utf8.truncate(name, PsstCoreProtocol.MAX_NAME_BYTES), secret)
    }
}

/** §3 / §5 acceptance rules. */
object LoRaEventRules {
    /**
     * A card is accepted only in an encrypted room, from its own user (sender == card.user_id), not from me, and only
     * when it is newer (origin_server_ts) than the card we have for that user.
     */
    fun acceptCard(
        card: MeshCoreCard,
        sender: String,
        me: String,
        roomEncrypted: Boolean,
        originServerTs: Long,
        knownTs: Long?,
    ): Boolean = roomEncrypted && sender == card.userId && sender != me && Hex.isLowerHex(card.pubkeyHex, 64) &&
        (knownTs == null || originServerTs > knownTs)

    /** A channel share is taken from any other member of an encrypted room. */
    fun acceptChannel(channel: MeshCoreChannel, sender: String, me: String, roomEncrypted: Boolean): Boolean =
        roomEncrypted && sender != me && Hex.isLowerHex(channel.secretHex, 32) && channel.name.isNotEmpty()
}
