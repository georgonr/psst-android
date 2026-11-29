/*
 * PSST (R-2612, L2-18): the "history cleared" cutoff — port of iOS PsstHistory/Model/HistoryMarker.swift.
 *
 * Room account data (per user and room, synced to all the user's devices, NOT end-to-end encrypted — so it holds only a
 * server timestamp and an event ID, never message content):
 *   type `eu.macet.psst.history_cleared`
 *   {"version": 1, "cleared_before_ts": <origin_server_ts in ms>, "cleared_before_event": "$…"}
 * Everything up to and including that event (origin_server_ts <= cleared_before_ts) is hidden on every own device.
 *
 * Global account data index of all cleared rooms (a hint for rooms not opened yet, read at start):
 *   type `eu.macet.psst.history_cleared_index`
 *   {"version": 1, "rooms": {"!room:psst.pro": {"cleared_before_ts": …, "cleared_before_event": "$…"}}}
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.history

import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asLong
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.common.asString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class HistoryClearedMarker(
    /** `origin_server_ts` (ms) of the newest event that is cleared (server clock, not the phone's). */
    val clearedBeforeTimestamp: Long,
    /** The newest cleared event, if known. */
    val clearedBeforeEventId: String?,
    val version: Int = CURRENT_VERSION,
) {
    fun toJsonObject(): JsonObject = JsonObject(
        buildMap {
            clearedBeforeEventId?.let { put("cleared_before_event", JsonPrimitive(it)) }
            put("cleared_before_ts", JsonPrimitive(clearedBeforeTimestamp))
            put("version", JsonPrimitive(version))
        }
    )

    /** The account data content JSON (sorted keys, as iOS). */
    val json: String get() = PsstJson.stringify(toJsonObject())

    /** A cutoff only ever moves forward: the later of the two. */
    fun merged(other: HistoryClearedMarker?): HistoryClearedMarker {
        other ?: return this
        return if (other.clearedBeforeTimestamp > clearedBeforeTimestamp) other else this
    }

    /** Whether an event (origin_server_ts in ms, event ID if known) lies at or before the cutoff. */
    fun hides(timestamp: Long, eventId: String?): Boolean {
        if (eventId != null && eventId == clearedBeforeEventId) return true
        return timestamp <= clearedBeforeTimestamp
    }

    companion object {
        const val EVENT_TYPE = "eu.macet.psst.history_cleared"
        const val CURRENT_VERSION = 1

        /** Parses an account data content; null for empty `{}` (never cleared / unset) or anything invalid. */
        fun parse(json: String?): HistoryClearedMarker? = fromObject(PsstJson.obj(json))

        /** Lenient: a missing version counts as 1, the timestamp may arrive as an integer, a float or a string. */
        fun fromObject(obj: JsonObject?): HistoryClearedMarker? {
            obj ?: return null
            val tsElement = obj["cleared_before_ts"] as? JsonPrimitive ?: return null
            val ts = if (tsElement.isString) tsElement.content.toLongOrNull() else tsElement.asLong()
            if (ts == null || ts < 0) return null
            val version = obj["version"].asLong()?.toInt() ?: 1
            val eventId = obj["cleared_before_event"].asString()?.takeIf { it.startsWith("$") }
            return HistoryClearedMarker(ts, eventId, version)
        }
    }
}

data class HistoryClearedIndex(val rooms: Map<String, HistoryClearedMarker> = emptyMap()) {
    val json: String
        get() {
            val kept = rooms.entries.sortedByDescending { it.value.clearedBeforeTimestamp }.take(MAXIMUM_ROOMS)
            val roomsJson = JsonObject(kept.associate { it.key to it.value.toJsonObject() })
            return PsstJson.stringify(JsonObject(mapOf("version" to JsonPrimitive(1), "rooms" to roomsJson)))
        }

    /** Adds / advances a room's cutoff. Returns the new index, or null when nothing changed. */
    fun record(roomId: String, marker: HistoryClearedMarker): HistoryClearedIndex? {
        val merged = marker.merged(rooms[roomId])
        if (merged == rooms[roomId]) return null
        return HistoryClearedIndex(rooms + (roomId to merged))
    }

    companion object {
        const val EVENT_TYPE = "eu.macet.psst.history_cleared_index"

        /** Account data content is limited to 64 KiB by the server: keep the newest entries only (~120 bytes each). */
        const val MAXIMUM_ROOMS = 400

        fun parse(json: String?): HistoryClearedIndex {
            val rooms = PsstJson.obj(json)?.get("rooms").asObject() ?: return HistoryClearedIndex()
            val parsed = rooms.mapNotNull { (roomId, value) ->
                if (!roomId.startsWith("!")) return@mapNotNull null
                HistoryClearedMarker.fromObject(value.asObject())?.let { roomId to it }
            }.toMap()
            return HistoryClearedIndex(parsed)
        }
    }
}

/** A neutral description of the timeline items so the cutoff filter is testable (the app maps its items onto it). */
sealed interface HistoryTimelineEntry {
    /** A real event (message, state event). Local echoes have no event ID. */
    data class Event(val timestamp: Long, val eventId: String?) : HistoryTimelineEntry

    /** A day divider: shown only while a visible event follows it before the next divider. */
    data object DayDivider : HistoryTimelineEntry

    /** The read marker: shown only when the next event after it is visible. */
    data object ReadMarker : HistoryTimelineEntry

    /** Anything else (pagination indicator, start of the room): always kept. */
    data object Other : HistoryTimelineEntry
}

object HistoryCutoffFilter {
    /** Indices of the entries that stay visible (timeline order: oldest first). */
    fun visibleIndices(entries: List<HistoryTimelineEntry>, marker: HistoryClearedMarker?): List<Int> {
        marker ?: return entries.indices.toList()
        val eventVisible = BooleanArray(entries.size) { index ->
            val entry = entries[index]
            entry is HistoryTimelineEntry.Event && !marker.hides(entry.timestamp, entry.eventId)
        }
        val result = mutableListOf<Int>()
        for ((index, entry) in entries.withIndex()) {
            when (entry) {
                is HistoryTimelineEntry.Event -> if (eventVisible[index]) result += index
                HistoryTimelineEntry.Other -> result += index
                HistoryTimelineEntry.DayDivider -> {
                    var next = index + 1
                    var keep = false
                    while (next < entries.size) {
                        if (entries[next] == HistoryTimelineEntry.DayDivider) break
                        if (eventVisible[next]) {
                            keep = true
                            break
                        }
                        next++
                    }
                    if (keep) result += index
                }
                HistoryTimelineEntry.ReadMarker -> {
                    var next = index + 1
                    while (next < entries.size && entries[next] !is HistoryTimelineEntry.Event) next++
                    if (next < entries.size && eventVisible[next]) result += index
                }
            }
        }
        return result
    }

    /** Whether the loaded timeline already reaches the cutoff (paginating further back would only load hidden history). */
    fun reachesCutoff(entries: List<HistoryTimelineEntry>, marker: HistoryClearedMarker?): Boolean {
        marker ?: return false
        return entries.any { it is HistoryTimelineEntry.Event && marker.hides(it.timestamp, it.eventId) }
    }

    /** Whether the room list must not preview the latest event (it lies before the cutoff). */
    fun hidesPreview(lastMessageTimestamp: Long?, marker: HistoryClearedMarker?): Boolean {
        if (marker == null || lastMessageTimestamp == null) return false
        return marker.hides(lastMessageTimestamp, null)
    }
}
