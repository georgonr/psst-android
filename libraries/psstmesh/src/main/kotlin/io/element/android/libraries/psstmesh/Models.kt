/*
 * PSST (D99): data model of the psst LoRa section (nodes, conversations, messages, peers) + persistence.
 * Node numbers and counters are UInt32 on the air; they are kept as Long (0..0xFFFFFFFF) here.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

@Serializable
sealed interface Conversation {
    /** Meshtastic channel index (0 = primary), broadcast. */
    @Serializable
    @SerialName("channel")
    data class Channel(val index: Int) : Conversation

    /** A node. */
    @Serializable
    @SerialName("direct")
    data class Direct(val node: Long) : Conversation
}

/** Who protects the message content on the air — shown on every message bubble. */
@Serializable
enum class MessageSecurity {
    /** psst X25519 + ChaCha20-Poly1305 (only the two psst users can read it). */
    PsstE2E,

    /** Meshtastic DM encrypted with the nodes' X25519 keys (AES-CCM); the radios can read it. */
    MeshtasticPki,

    /** Meshtastic channel key (AES-CTR, shared by everybody with the channel key). */
    MeshtasticChannel,

    /** Channel with the published default key "AQ==" — effectively readable by anyone. */
    MeshtasticDefaultKey,

    /** Channel without encryption. */
    None,
}

/** Why an outgoing message failed (the UI turns it into a text). */
@Serializable
sealed interface FailReason {
    /** Routing error reported by the radio (Meshtastic Routing.Error name, e.g. MAX_RETRANSMIT). */
    @Serializable
    @SerialName("routing")
    data class Routing(val error: String) : FailReason

    /** Direct message without ACK of the destination within [seconds]. */
    @Serializable
    @SerialName("ack_timeout")
    data class AckTimeout(val seconds: Int) : FailReason

    /** The radio never reported that it transmitted the broadcast. */
    @Serializable
    @SerialName("not_sent")
    data object NotSent : FailReason

    /** The connection to the radio was lost before the message was handed over. */
    @Serializable
    @SerialName("connection_lost")
    data object ConnectionLost : FailReason
}

@Serializable
sealed interface DeliveryState {
    /** Handed to the radio. */
    @Serializable
    @SerialName("queued")
    data object Queued : DeliveryState

    /** Radio accepted it / it was transmitted (implicit ACK: a neighbour relayed it). */
    @Serializable
    @SerialName("sent")
    data object Sent : DeliveryState

    /** ACK from the destination node (direct messages). */
    @Serializable
    @SerialName("delivered")
    data object Delivered : DeliveryState

    /** Routing error / timeout / no radio. */
    @Serializable
    @SerialName("failed")
    data class Failed(val reason: FailReason) : DeliveryState

    val isFinal: Boolean get() = this is Delivered || this is Failed
}

@Serializable
data class LoRaMessage(
    val id: String,
    val conversation: Conversation,
    val outgoing: Boolean,
    val fromNode: Long,
    val text: String,
    /** epoch ms */
    val date: Long,
    val security: MessageSecurity,
    val state: DeliveryState,
    /** Meshtastic packet IDs of this message (several for a chunked psst E2E message) and which of them are ACKed. */
    val packetIds: List<Long> = emptyList(),
    val ackedPacketIds: List<Long> = emptyList(),
    val relayedPacketIds: List<Long> = emptyList(),
    val chunks: Int = 1,
    val rxSnr: Float? = null,
    val rxRssi: Int? = null,
    val hops: Int? = null,
    /** epoch ms of the last routing report */
    val lastActivity: Long? = null,
)

@Serializable
data class MeshNode(
    val num: Long,
    /** "!a1b2c3d4" */
    val userId: String = userId(num),
    val longName: String = "",
    val shortName: String = "",
    val hwModel: String = "",
    /** Whether the radio knows the node's Meshtastic PKI key (not the psst key). */
    val hasPkiKey: Boolean = false,
    /** epoch ms */
    val lastHeard: Long? = null,
    val snr: Float? = null,
    val rssi: Int? = null,
    val hopsAway: Int? = null,
    /** 0–100, 101 = powered */
    val batteryLevel: Int? = null,
    val voltage: Float? = null,
    val viaMqtt: Boolean = false,
) {
    val displayName: String get() = longName.ifEmpty { userId }

    companion object {
        fun userId(num: Long): String = "!%08x".format(num and 0xFFFF_FFFFL)

        /** Parses "!a1b2c3d4", "a1b2c3d4" or a decimal node number. */
        fun parse(s: String?): Long? {
            val t = s?.trim().orEmpty()
            if (t.isEmpty()) return null
            if (t.startsWith("!")) return t.drop(1).toLongOrNull(16)?.takeIf { it in 1..0xFFFF_FFFFL }
            return (t.toLongOrNull() ?: t.toLongOrNull(16))?.takeIf { it in 1..0xFFFF_FFFFL }
        }
    }
}

/** Persisted as its `psstlab1:` text. */
object PeerCardSerializer : KSerializer<PeerCard> {
    override val descriptor = PrimitiveSerialDescriptor("psst.PeerCard", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: PeerCard) = encoder.encodeString(value.encoded)
    override fun deserialize(decoder: Decoder): PeerCard = PeerCard.find(decoder.decodeString()) ?: error("invalid stored peer card")
}

/** A psst contact whose key + LoRa node we know (from the psst chat or a QR code). */
@Serializable
data class LabPeer(
    @Serializable(with = PeerCardSerializer::class)
    val card: PeerCard,
    /** "matrix" | "qr" */
    val source: String,
    /** epoch ms */
    val linkedAt: Long,
    /** last counter used for messages TO this peer */
    val sendCounter: Long = 0,
) {
    companion object {
        const val SOURCE_MATRIX = "matrix"
        const val SOURCE_QR = "qr"
    }
}

@Serializable
data class ChannelInfo(
    val index: Int,
    val name: String,
    /** PRIMARY / SECONDARY */
    val role: String,
    /** 0 none, 1 default-key alias, 16 AES-128, 32 AES-256 */
    val pskLength: Int,
) {
    val security: MessageSecurity
        get() = when (pskLength) {
            0 -> MessageSecurity.None
            1 -> MessageSecurity.MeshtasticDefaultKey // 1-byte PSK = index of the well-known default key (published)
            else -> MessageSecurity.MeshtasticChannel
        }
}

/** Everything the LoRa section keeps between launches (messages, peers, counters, replay windows, last device). */
@Serializable
data class LabState(
    val messages: List<LoRaMessage> = emptyList(),
    val peers: Map<Long, LabPeer> = emptyMap(),
    val replayWindows: Map<Long, ReplayWindow> = emptyMap(),
    val nodes: Map<Long, MeshNode> = emptyMap(),
    val myNodeNum: Long? = null,
    val lastDeviceId: String? = null,
    val lastDeviceName: String? = null,
    /** Matrix user → when we sent our card into the chat with them (for the UI: "your card was sent") */
    val cardsSentTo: Map<String, Long> = emptyMap(),
)

// MARK: - Persistence

interface LabStateStore {
    fun load(): LabState
    fun save(state: LabState)
}

/** JSON file, written atomically (temp file + rename). */
class JsonFileLabStateStore(private val file: File) : LabStateStore {
    override fun load(): LabState = try {
        if (file.exists()) json.decodeFromString(LabState.serializer(), file.readText()) else LabState()
    } catch (e: Exception) {
        LabState()
    }

    @Synchronized
    override fun save(state: LabState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(LabState.serializer(), state))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        internal val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            allowSpecialFloatingPointValues = true
        }
    }
}

/** In-memory store (tests, previews). */
class InMemoryLabStateStore(private var state: LabState = LabState()) : LabStateStore {
    override fun load(): LabState = state
    override fun save(state: LabState) {
        this.state = state
    }
}

// MARK: - Private key storage

fun interface LabKeyStore {
    fun loadOrCreateIdentity(): LabIdentity
}

/** File key store for the JVM test tool (0600 file). The app uses a key store protected by the Android Keystore. */
class FileKeyStore(private val file: File) : LabKeyStore {
    override fun loadOrCreateIdentity(): LabIdentity {
        if (file.exists()) return LabIdentity(file.readBytes())
        val id = LabIdentity.generate(SecureRandom())
        file.parentFile?.mkdirs()
        file.writeBytes(id.rawPrivateKey)
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        return id
    }
}
