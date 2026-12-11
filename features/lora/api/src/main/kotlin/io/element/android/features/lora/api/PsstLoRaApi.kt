/*
 * PSST (LORA-CORE): what the rest of psst needs from LoRa (lora-work/SPEC.md).
 *
 * - [PsstLoRaService] (session scope): started with the session (reconnects the remembered psstCore radio, sends
 *   cards, routes incoming LoRa messages to rooms), and shows the one-time Meshtastic migration notice (§9).
 * - [PsstLoRaRoomExtension] (room scope): LoRa messages of the room for the timeline (interleaved by time), the
 *   compact line that replaces card / channel events, the composer banner / "Len LoRa" / byte counter, the send
 *   interception and the LoRa section of the room details.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface PsstLoRaService {
    /** Called once when the session's UI starts (LoggedInFlowNode). Idempotent. */
    fun start()

    /** The one-time "LoRa now uses psstCore" dialog (§9), shown on top of the logged-in screens. */
    @Composable
    fun MigrationNotice()

    companion object {
        val None = object : PsstLoRaService {
            override fun start() = Unit

            @Composable
            override fun MigrationNotice() = Unit
        }
    }
}

enum class PsstLoRaStatus { Sending, Sent, Delivered, NotDelivered }

/** A LoRa message shown in a room's timeline. */
@Immutable
data class PsstLoRaTimelineMessage(
    val id: String,
    val isMine: Boolean,
    /** Display name of the sender (psst user or radio name); null for own messages. */
    val senderName: String?,
    val text: String,
    val timestampMs: Long,
    /** Only for own messages. */
    val status: PsstLoRaStatus?,
    val snr: Float?,
    val rssi: Int?,
)

/** What the composer does with a text when LoRa may take it. */
enum class PsstLoRaSendResult {
    /** Not for LoRa: send via Matrix as usual. */
    NotHandled,

    /** Sent via LoRa only: reset the composer, do not send via Matrix. */
    SentViaLoRa,

    /** For LoRa but not sendable (too long, no radio): keep the text, the composer bar explains why. */
    Blocked,
}

interface PsstLoRaRoomExtension {
    /** LoRa messages of this room, oldest first. */
    val timelineMessages: Flow<List<PsstLoRaTimelineMessage>>

    /** §4: the room has a LoRa link (DM with a known card, or a room linked to a channel) → "🌐 Internet" labels. */
    val hasLink: Flow<Boolean>

    /** "Len LoRa" is on: attachments and voice messages are disabled. */
    val isLoRaOnly: Flow<Boolean>

    /**
     * Every message event of the timeline (full event JSON) goes through here. A psstCore card / channel share is
     * taken in (acceptance rules §3 / §5) and the compact line that replaces its bubble is returned; null otherwise.
     */
    suspend fun timelineLine(eventJson: String?, senderId: String, timestampMs: Long): String?

    /** Called by the composer before sending [text] via Matrix. */
    suspend fun interceptSend(text: String): PsstLoRaSendResult

    /** Manual resend of a "not delivered" message. */
    fun resend(messageId: String)

    /** Offline offer / "📡 Len LoRa" / byte counter, right above the composer. [onSendViaLoRa] sends the composer text. */
    @Composable
    fun ComposerBar(composerText: String, onSendViaLoRa: () -> Unit, modifier: Modifier)

    /** The LoRa section of the room details. */
    @Composable
    fun Settings()

    /** One LoRa message in the timeline ("📡 LoRa" label, status of own ones, resend). */
    @Composable
    fun TimelineMessage(message: PsstLoRaTimelineMessage, modifier: Modifier)

    /** The small "🌐 Internet" label in the footer of Matrix messages (only rendered in rooms with a LoRa link). */
    @Composable
    fun InternetLabel(modifier: Modifier)

    companion object {
        val None = object : PsstLoRaRoomExtension {
            override val timelineMessages: Flow<List<PsstLoRaTimelineMessage>> = flowOf(emptyList())
            override val hasLink: Flow<Boolean> = flowOf(false)
            override val isLoRaOnly: Flow<Boolean> = flowOf(false)

            override suspend fun timelineLine(eventJson: String?, senderId: String, timestampMs: Long): String? = null

            override suspend fun interceptSend(text: String) = PsstLoRaSendResult.NotHandled

            override fun resend(messageId: String) = Unit

            @Composable
            override fun ComposerBar(composerText: String, onSendViaLoRa: () -> Unit, modifier: Modifier) = Unit

            @Composable
            override fun Settings() = Unit

            @Composable
            override fun TimelineMessage(message: PsstLoRaTimelineMessage, modifier: Modifier) = Unit

            @Composable
            override fun InternetLabel(modifier: Modifier) = Unit
        }
    }
}

/** Provided by the messages screen (MessagesNode). */
val LocalPsstLoRaRoomExtension = staticCompositionLocalOf { PsstLoRaRoomExtension.None }

/** §4: true in rooms with a LoRa link — Matrix messages then show "🌐 Internet" next to their time. */
val LocalPsstLoRaLinked = compositionLocalOf { false }
