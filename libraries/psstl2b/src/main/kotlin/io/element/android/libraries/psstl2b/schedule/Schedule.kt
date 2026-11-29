/*
 * PSST (R-2612, L2-09): scheduled and repeating messages — model, scheduling math and the MSC4140 delayed events API.
 * Port of iOS PsstTools/Schedule/ScheduleModel.swift + DelayedEventsAPI.swift.
 *
 * Occurrence n of a schedule is always computed from the first date (the anchor), never from the previous occurrence:
 * a monthly message on the 31st goes out on Feb 28/29, then again on Mar 31 (no drift), and a daily message at 09:00
 * stays at 09:00 local time across daylight saving changes.
 *
 * Encrypted rooms (or unknown encryption) = on this device; unencrypted rooms with MSC4140 = on the server:
 *   PUT  /_matrix/client/v3/rooms/{roomId}/send/{type}/{txnId}?org.matrix.msc4140.delay=<ms>  → {"delay_id": "…"}
 *   GET  /_matrix/client/unstable/org.matrix.msc4140/delayed_events                          → {"delayed_events": […]}
 *   POST /_matrix/client/unstable/org.matrix.msc4140/delayed_events/{delay_id}  {"action": "cancel"|"send"|"restart"}
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.schedule

import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asArray
import io.element.android.libraries.psstl2b.common.asBoolean
import io.element.android.libraries.psstl2b.common.asLong
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.common.asString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

enum class ScheduleRepeat(val raw: String) {
    NEVER("never"), DAILY("daily"), WEEKLY("weekly"), MONTHLY("monthly");

    companion object {
        fun of(raw: String?) = entries.firstOrNull { it.raw == raw } ?: NEVER
    }
}

/** Where a scheduled message waits until it is sent. */
enum class ScheduleMode(val raw: String) {
    /** Encrypted room: the text stays on this phone and psst sends it (end-to-end encrypted) when due. */
    DEVICE("device"),

    /** Unencrypted room: the server holds the message as an MSC4140 delayed event and sends it itself. */
    SERVER("server");

    companion object {
        fun of(raw: String?) = entries.firstOrNull { it.raw == raw } ?: DEVICE
    }
}

enum class RoomEncryption { ENCRYPTED, NOT_ENCRYPTED, UNKNOWN }

object ScheduleModeResolver {
    /** The server only when the room is known to be unencrypted AND supports MSC4140 (unknown counts as encrypted). */
    fun mode(encryption: RoomEncryption, serverSupportsDelayedEvents: Boolean): ScheduleMode =
        if (encryption == RoomEncryption.NOT_ENCRYPTED && serverSupportsDelayedEvents) ScheduleMode.SERVER else ScheduleMode.DEVICE
}

data class Occurrence(val index: Int, val timeMs: Long)

object ScheduleMath {
    /** Occurrence [index] (0 = the anchor itself), null for index > 0 of a one-off message. */
    fun occurrence(index: Int, anchorMs: Long, rule: ScheduleRepeat, zone: ZoneId): Long? {
        if (index < 0) return null
        if (index == 0) return anchorMs
        val anchor = Instant.ofEpochMilli(anchorMs).atZone(zone)
        val date = when (rule) {
            ScheduleRepeat.NEVER -> return null
            ScheduleRepeat.DAILY -> anchor.plusDays(index.toLong())
            ScheduleRepeat.WEEKLY -> anchor.plusDays(7L * index)
            ScheduleRepeat.MONTHLY -> anchor.plusMonths(index.toLong()) // clamps to the month's last day
        }
        return date.toInstant().toEpochMilli()
    }

    /** The first occurrence strictly after [afterMs], with its index (null when a one-off message lies in the past). */
    fun next(afterMs: Long, anchorMs: Long, rule: ScheduleRepeat, zone: ZoneId): Occurrence? {
        if (anchorMs > afterMs) return Occurrence(0, anchorMs)
        if (rule == ScheduleRepeat.NEVER) return null
        val period = when (rule) {
            ScheduleRepeat.DAILY -> 86_400_000L
            ScheduleRepeat.WEEKLY -> 7 * 86_400_000L
            ScheduleRepeat.MONTHLY -> 28 * 86_400_000L
            ScheduleRepeat.NEVER -> 1L
        }
        var index = maxOf(1, ((afterMs - anchorMs) / period).toInt() - 2)
        while (true) {
            val candidate = occurrence(index, anchorMs, rule, zone) ?: return null
            if (candidate > afterMs) return Occurrence(index, candidate)
            index++
        }
    }

    /** Up to [limit] occurrences from index [fromIndex] on, not later than [notAfterMs]. */
    fun occurrences(fromIndex: Int, limit: Int, notAfterMs: Long, anchorMs: Long, rule: ScheduleRepeat, zone: ZoneId): List<Occurrence> {
        val result = mutableListOf<Occurrence>()
        var index = fromIndex
        while (result.size < limit) {
            val date = occurrence(index, anchorMs, rule, zone) ?: break
            if (date > notAfterMs) break
            result += Occurrence(index, date)
            index++
        }
        return result
    }
}

/** One MSC4140 delayed event the server holds for a scheduled message. */
data class ServerDelay(val delayId: String, val index: Int, val timeMs: Long)

enum class ScheduleProblem(val raw: String) {
    SEND_FAILED("sendFailed"), SERVER_REJECTED("serverRejected"), DELAY_TOO_LONG("delayTooLong");

    companion object {
        fun of(raw: String?) = entries.firstOrNull { it.raw == raw }
    }
}

data class ScheduledMessage(
    val id: String = UUID.randomUUID().toString(),
    val accountId: String,
    val roomId: String,
    val roomName: String,
    val body: String,
    /** The first send date (ms); repeats are computed from it. */
    val anchorMs: Long,
    val repeat: ScheduleRepeat,
    val mode: ScheduleMode,
    /** Device mode: index of the next occurrence still to send. */
    val nextIndex: Int = 0,
    /** Server mode: delayed events waiting on the server. */
    val serverDelays: List<ServerDelay> = emptyList(),
    /** Server mode: the next occurrence index not yet handed to the server. */
    val nextServerIndex: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastSentAtMs: Long? = null,
    val sentCount: Int = 0,
    val problem: ScheduleProblem? = null,
) {
    /** The time the message goes out next (null when nothing is left). */
    fun nextTimeMs(zone: ZoneId): Long? = when (mode) {
        ScheduleMode.DEVICE -> ScheduleMath.occurrence(nextIndex, anchorMs, repeat, zone)
        ScheduleMode.SERVER -> serverDelays.minOfOrNull { it.timeMs }
    }

    fun toJson(): JsonObject = PsstJson.obj(
        "id" to id,
        "accountID" to accountId,
        "roomID" to roomId,
        "roomName" to roomName,
        "body" to body,
        "anchor" to anchorMs,
        "repeatRule" to repeat.raw,
        "mode" to mode.raw,
        "nextIndex" to nextIndex,
        "serverDelays" to JsonArray(serverDelays.map { PsstJson.obj("delayID" to it.delayId, "index" to it.index, "date" to it.timeMs) }),
        "nextServerIndex" to nextServerIndex,
        "createdAt" to createdAtMs,
        "lastSentAt" to lastSentAtMs,
        "sentCount" to sentCount,
        "problem" to problem?.raw,
    )

    companion object {
        fun fromJson(obj: JsonObject): ScheduledMessage? = ScheduledMessage(
            id = obj["id"].asString() ?: return null,
            accountId = obj["accountID"].asString() ?: return null,
            roomId = obj["roomID"].asString() ?: return null,
            roomName = obj["roomName"].asString().orEmpty(),
            body = obj["body"].asString() ?: return null,
            anchorMs = obj["anchor"].asLong() ?: return null,
            repeat = ScheduleRepeat.of(obj["repeatRule"].asString()),
            mode = ScheduleMode.of(obj["mode"].asString()),
            nextIndex = obj["nextIndex"].asLong()?.toInt() ?: 0,
            serverDelays = obj["serverDelays"].asArray()?.mapNotNull { element ->
                val d = element.asObject() ?: return@mapNotNull null
                ServerDelay(d["delayID"].asString() ?: return@mapNotNull null, d["index"].asLong()?.toInt() ?: 0, d["date"].asLong() ?: 0)
            }.orEmpty(),
            nextServerIndex = obj["nextServerIndex"].asLong()?.toInt() ?: 0,
            createdAtMs = obj["createdAt"].asLong() ?: 0,
            lastSentAtMs = obj["lastSentAt"].asLong(),
            sentCount = obj["sentCount"].asLong()?.toInt() ?: 0,
            problem = ScheduleProblem.of(obj["problem"].asString()),
        )

        fun encodeList(messages: List<ScheduledMessage>): String = PsstJson.stringify(JsonArray(messages.map { it.toJson() }))

        /** null when the text is not a list (corrupt file): the caller must not overwrite it. */
        fun decodeList(text: String?): List<ScheduledMessage>? {
            if (text.isNullOrBlank()) return emptyList()
            val array = PsstJson.parse(text).asArray() ?: return null
            return array.mapNotNull { it.asObject()?.let(::fromJson) }
        }
    }
}

data class DelayedEventInfo(val delayId: String, val roomId: String?, val type: String?, val delayMs: Long?, val runningSinceMs: Long?) {
    val dueMs: Long? get() = if (delayMs != null && runningSinceMs != null) runningSinceMs + delayMs else null
}

object DelayedEventsApi {
    const val UNSTABLE_FEATURE = "org.matrix.msc4140"
    const val DELAY_QUERY_PARAMETER = "org.matrix.msc4140.delay"

    /** The longest delay psst asks for (the psst server allows `max_event_delay_duration` = 366 days). */
    const val MAXIMUM_DELAY_MS = 365L * 86_400_000L

    /** How many future occurrences of a repeating message are kept on the server. */
    const val REPEATS_AHEAD = 10

    const val LIST_PATH = "/_matrix/client/unstable/org.matrix.msc4140/delayed_events"

    fun supportsDelayedEvents(versionsJson: String?): Boolean =
        PsstJson.obj(versionsJson)?.get("unstable_features").asObject()?.get(UNSTABLE_FEATURE).asBoolean() == true

    /** The text message content sent as a delayed event. */
    fun textContent(body: String): String = PsstJson.stringify(PsstJson.obj("msgtype" to "m.text", "body" to body))

    fun sendPath(roomId: String, transactionId: String, eventType: String = "m.room.message"): String =
        "/_matrix/client/v3/rooms/${segment(roomId)}/send/${segment(eventType)}/${segment(transactionId)}"

    fun updatePath(delayId: String): String = "$LIST_PATH/${segment(delayId)}"

    fun updateBody(action: String): String = PsstJson.stringify(PsstJson.obj("action" to action))

    fun parseDelayId(json: String?): String? = PsstJson.obj(json)?.get("delay_id").asString()?.takeIf { it.isNotEmpty() }

    /** Parses the list. Accepts the original MSC shape (`delayed_events`) and the later one (`scheduled`). */
    fun parseList(json: String?): Pair<List<DelayedEventInfo>, String?>? {
        val obj = PsstJson.obj(json) ?: return null
        val raw = obj["delayed_events"].asArray() ?: obj["scheduled"].asArray() ?: JsonArray(emptyList())
        val events = raw.mapNotNull { element ->
            val entry = element.asObject() ?: return@mapNotNull null
            DelayedEventInfo(
                delayId = entry["delay_id"].asString() ?: return@mapNotNull null,
                roomId = entry["room_id"].asString(),
                type = entry["type"].asString(),
                delayMs = entry["delay"].asLong(),
                runningSinceMs = entry["running_since"].asLong(),
            )
        }
        return events to obj["next_batch"].asString()
    }

    /** Percent-encodes one path segment (never `/`, `?`, `#`, `%` raw). */
    fun segment(value: String): String {
        val allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~!$&'()*+,;=:@"
        val bytes = value.toByteArray(Charsets.UTF_8)
        return buildString {
            for (b in bytes) {
                val c = (b.toInt() and 0xFF).toChar()
                if (b >= 0 && allowed.indexOf(c) >= 0) append(c) else append("%" + "%02X".format(b.toInt() and 0xFF))
            }
        }
    }

    /** RFC 3986 unreserved only (so `&`, `=`, `+`, non-ASCII letters are always percent-encoded). */
    fun queryValue(value: String): String {
        val allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        return buildString {
            for (b in value.toByteArray(Charsets.UTF_8)) {
                val c = (b.toInt() and 0xFF).toChar()
                if (b >= 0 && allowed.indexOf(c) >= 0) append(c) else append("%" + "%02X".format(b.toInt() and 0xFF))
            }
        }
    }
}

/** A Matrix error body: {"errcode": "...", "error": "..."}. */
data class MatrixErrorBody(val status: Int, val errcode: String?, val message: String?) {
    companion object {
        fun parse(status: Int, body: String?): MatrixErrorBody {
            val obj = PsstJson.obj(body)
            return MatrixErrorBody(status, obj?.get("errcode").asString(), obj?.get("error").asString())
        }
    }
}

