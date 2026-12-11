/*
 * PSST (LORA-CORE): small rules shared with iOS (lora-work/SPEC.md §2, §4, §5, §7): Slovak preset, public / hashtag
 * channel keys, channel slot choice, battery %, "name: text" of channel messages, sender lookup by key prefix.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import java.security.MessageDigest
import kotlin.math.abs

/** §2: 869.618 MHz, BW 62.5 kHz, SF 7, CR 5. */
object SlovakPreset {
    val params = RadioParams(freqKhz = 869_618, bwHz = 62_500, sf = 7, cr = 5)

    /**
     * True when the radio already uses the preset. The firmware keeps the frequency as a float in MHz and reports
     * `(uint32)(freq * 1000)`, so 869.618 can come back as 869617: ±1 kHz / ±1 Hz is tolerated.
     */
    fun matches(p: RadioParams): Boolean =
        abs(p.freqKhz - params.freqKhz) <= 1 && abs(p.bwHz - params.bwHz) <= 1 && p.sf == params.sf && p.cr == params.cr
}

enum class ChannelKind { Empty, Public, Hashtag, Private }

sealed interface SlotChoice {
    /** The secret is already in this slot: reuse it. */
    data class Existing(val index: Int) : SlotChoice

    data class Free(val index: Int) : SlotChoice

    data object NoFreeSlot : SlotChoice
}

object PsstChannels {
    const val PUBLIC_NAME = "Public"
    const val PUBLIC_SECRET_HEX = "8b3387e9c5cdea6ac9e5edbaa115cd72"
    val publicSecret: ByteArray get() = Hex.decode(PUBLIC_SECRET_HEX)

    /** "#Test", "test", " #test " → "#test"; null when nothing usable is left. */
    fun normalizeHashtag(input: String): String? {
        val core = input.trim().removePrefix("#").trim().lowercase()
        if (core.isEmpty() || core.any { it.isWhitespace() || it == '#' }) return null
        return Utf8.truncate("#$core", PsstCoreProtocol.MAX_NAME_BYTES)
    }

    /** First 16 bytes of SHA-256("#name") of the lowercase name with '#'. */
    fun hashtagSecret(name: String): ByteArray {
        val normalized = normalizeHashtag(name) ?: error("invalid hashtag")
        return MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8)).copyOf(PsstCoreProtocol.CHANNEL_SECRET_SIZE)
    }

    fun kind(slot: ChannelSlot): ChannelKind = when {
        slot.isEmpty -> ChannelKind.Empty
        slot.secret.contentEquals(publicSecret) -> ChannelKind.Public
        slot.name.startsWith("#") && normalizeHashtag(slot.name)?.let { hashtagSecret(it).contentEquals(slot.secret) } == true -> ChannelKind.Hashtag
        else -> ChannelKind.Private
    }

    /** §5: reuse a slot that already has [secret], else the first free slot (empty name + zero secret). */
    fun chooseSlot(slots: List<ChannelSlot>, secret: ByteArray): SlotChoice {
        slots.firstOrNull { !it.isEmpty && it.secret.contentEquals(secret) }?.let { return SlotChoice.Existing(it.index) }
        slots.filter { it.isEmpty }.minByOrNull { it.index }?.let { return SlotChoice.Free(it.index) }
        return SlotChoice.NoFreeSlot
    }

    /** Name of a private channel created from a psst room: the room name cut to 31 UTF-8 bytes. */
    fun privateChannelName(roomName: String): String = Utf8.truncate(roomName.trim().ifEmpty { "psst" }, PsstCoreProtocol.MAX_NAME_BYTES)
}

object Battery {
    const val EMPTY_MV = 3300
    const val FULL_MV = 4200

    /** Linear estimate 3.3 V → 0 %, 4.2 V → 100 %; null when the radio reports no voltage. */
    fun percent(milliVolts: Int): Int? {
        if (milliVolts <= 0) return null
        return ((milliVolts - EMPTY_MV) * 100 / (FULL_MV - EMPTY_MV)).coerceIn(0, 100)
    }
}

object ChannelText {
    data class Parts(val senderName: String?, val text: String)

    /** "<node name>: <text>" (BaseChatMesh::sendGroupMessage) split at the first ": ". */
    fun split(raw: String): Parts {
        val i = raw.indexOf(": ")
        if (i <= 0) return Parts(null, raw)
        return Parts(raw.substring(0, i), raw.substring(i + 2))
    }

    /** Bytes a channel text may have: MAX_TEXT_LEN minus the "<name>: " prefix the radio adds. */
    fun maxTextBytes(nodeName: String): Int = PsstCoreProtocol.MAX_TEXT_LEN - Utf8.byteLength(nodeName) - 2
}

object Routing {
    /** The key (64 hex) of [keysByOwner] whose first 6 bytes are [prefix]; returns the owner. */
    fun <T> ownerOfPrefix(prefix: ByteArray, keysByOwner: Map<T, String>): T? {
        val p = Hex.encode(prefix.copyOf(PsstCoreProtocol.PUB_KEY_PREFIX_SIZE))
        return keysByOwner.entries.firstOrNull { it.value.lowercase().startsWith(p) }?.key
    }

    /** The owner whose card name is exactly [nodeName] (channel messages carry only the radio name). */
    fun <T> ownerOfName(nodeName: String?, namesByOwner: Map<T, String>): T? {
        if (nodeName.isNullOrEmpty()) return null
        return namesByOwner.entries.firstOrNull { it.value == nodeName }?.key
    }
}
