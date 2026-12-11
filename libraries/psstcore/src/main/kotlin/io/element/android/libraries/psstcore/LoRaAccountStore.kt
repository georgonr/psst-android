/*
 * PSST (LORA-CORE): what one psst account keeps about LoRa on this phone (SPEC §3–§6): accepted cards of psst
 * contacts, which card (pubkey) was sent into which DM, channels linked to rooms (incl. their secrets), "Len LoRa"
 * rooms and the LoRa messages themselves (they are never posted to Matrix).
 *
 * Stored as one JSON file per account in the app's no-backup files dir (app-private, not part of Android backups, so
 * channel secrets never leave the phone); written atomically (tmp + rename); deleted with the account (logout).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PsstLoRaContact(
    val userId: String,
    val pubkeyHex: String,
    val name: String,
    /** The DM in which the card was accepted (incoming direct messages of this contact go there). */
    val roomId: String,
    /** origin_server_ts of the accepted card. */
    val cardTs: Long,
)

@Serializable
data class LinkedChannel(
    val roomId: String,
    val name: String,
    val secretHex: String,
    /** True when this phone created it (and shared it into the room). */
    val createdHere: Boolean = false,
)

@Serializable
enum class LoRaMessageStatus { Sending, Sent, Delivered, NotDelivered, Received }

@Serializable
data class StoredLoRaMessage(
    val id: String,
    /** The psst room this message belongs to; null = "Other LoRa messages" (LoRa tab). */
    val roomId: String? = null,
    /** For public / hashtag channels and unknown senders: "ch:<secret hex>" or "dm:<6-byte prefix hex>". */
    val conversationKey: String? = null,
    val outgoing: Boolean,
    val senderUserId: String? = null,
    /** The radio name of the sender (channel messages, unknown senders). */
    val senderName: String? = null,
    val text: String,
    val timestampMs: Long,
    val status: LoRaMessageStatus,
    val snr: Float? = null,
    val rssi: Int? = null,
    /** Hops of the flood path, null = direct route. */
    val hops: Int? = null,
    /** Direct message target (pubkey hex) for a manual resend. */
    val targetPubkeyHex: String? = null,
    val channelSecretHex: String? = null,
)

@Serializable
data class LoRaAccountState(
    val contacts: Map<String, PsstLoRaContact> = emptyMap(),
    /** roomId → pubkey hex of the card this phone sent there. */
    val cardsSent: Map<String, String> = emptyMap(),
    /** roomId → channel linked to that room. */
    val channels: Map<String, LinkedChannel> = emptyMap(),
    val loraOnlyRooms: Set<String> = emptySet(),
    /** Channel shares the user removed from the radio: not added again from the room timeline. */
    val removedChannelSecrets: Set<String> = emptySet(),
    val messages: List<StoredLoRaMessage> = emptyList(),
) {
    fun contactByPrefix(prefix: ByteArray): PsstLoRaContact? =
        Routing.ownerOfPrefix(prefix, contacts.mapValues { it.value.pubkeyHex })?.let { contacts[it] }

    fun contactByName(nodeName: String?): PsstLoRaContact? =
        Routing.ownerOfName(nodeName, contacts.mapValues { it.value.name })?.let { contacts[it] }

    fun contactInRoom(roomId: String): PsstLoRaContact? = contacts.values.firstOrNull { it.roomId == roomId }

    fun channelBySecret(secretHex: String): LinkedChannel? = channels.values.firstOrNull { it.secretHex == secretHex }

    /** §4: a room has a LoRa link when it is a DM with a known card or is linked to a channel. */
    fun hasLink(roomId: String): Boolean = contactInRoom(roomId) != null || channels.containsKey(roomId)

    fun withMessage(m: StoredLoRaMessage): LoRaAccountState =
        copy(messages = (messages.filterNot { it.id == m.id } + m).sortedBy { it.timestampMs }.takeLast(MAX_MESSAGES))

    fun updateMessage(id: String, f: (StoredLoRaMessage) -> StoredLoRaMessage): LoRaAccountState =
        copy(messages = messages.map { if (it.id == id) f(it) else it })

    companion object {
        const val MAX_MESSAGES = 2000
    }
}

class LoRaAccountStore(private val file: File) {
    @Volatile private var cached: LoRaAccountState? = null

    @Synchronized
    fun load(): LoRaAccountState {
        cached?.let { return it }
        val s = runCatching { if (file.exists()) json.decodeFromString(LoRaAccountState.serializer(), file.readText()) else null }.getOrNull()
            ?: LoRaAccountState()
        cached = s
        return s
    }

    @Synchronized
    fun update(f: (LoRaAccountState) -> LoRaAccountState): LoRaAccountState {
        val next = f(load())
        cached = next
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(LoRaAccountState.serializer(), next))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        return next
    }

    @Synchronized
    fun delete() {
        cached = LoRaAccountState()
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}
