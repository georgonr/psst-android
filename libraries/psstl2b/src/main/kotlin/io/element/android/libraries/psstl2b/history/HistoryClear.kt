/*
 * PSST (R-2612, L2-18): "clear for everyone" planning and the two clears — port of iOS PsstHistory
 * RedactionPlanning.swift, HistoryClearService.swift and HistoryServerAPI.swift (the parsing part).
 *
 * Only for me: cutoff = the room's newest event (server timestamp) → room account data marker + index entry → applied
 * locally (timeline, room list, search index hide / drop it).
 * For everyone: the same marker first, then every event before the cutoff that may be redacted (planner + power levels)
 * is redacted, newest first, in batches of 20 with a pause; HTTP 429 waits `retry_after_ms`. The job is persisted, so a
 * clear interrupted by the app being closed continues at the next start.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.history

import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asArray
import io.element.android.libraries.psstl2b.common.asLong
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.common.asString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

data class RedactionPermissions(
    val canRedactOwn: Boolean,
    val canRedactOthers: Boolean,
    /** Shown in the confirmation dialog ("your level 0, deleting others needs 50"). */
    val ownLevel: Long,
    val redactLevel: Long,
) {
    companion object {
        /**
         * From an `m.room.power_levels` content (null = no power levels event: the creator has 100, everybody else 0).
         * Room v12 (MSC4289) creators are above every level.
         */
        fun fromPowerLevels(contentJson: String?, ownUserId: String, creatorIds: Set<String> = emptySet()): RedactionPermissions {
            val isCreator = ownUserId in creatorIds
            val content = PsstJson.obj(contentJson)
            if (content == null) {
                val own = if (isCreator) 100L else 0L
                return RedactionPermissions(canRedactOwn = true, canRedactOthers = own >= 50, ownLevel = own, redactLevel = 50)
            }
            fun level(value: Any?): Long? {
                val primitive = value as? JsonPrimitive ?: return null
                return if (primitive.isString) primitive.content.toLongOrNull() else primitive.asLong()
            }
            val users = content["users"].asObject() ?: JsonObject(emptyMap())
            val events = content["events"].asObject() ?: JsonObject(emptyMap())
            val usersDefault = level(content["users_default"]) ?: 0
            val eventsDefault = level(content["events_default"]) ?: 0
            val redact = level(content["redact"]) ?: 50
            val redactionEvent = level(events["m.room.redaction"]) ?: eventsDefault
            val own = if (isCreator) Long.MAX_VALUE else (level(users[ownUserId]) ?: usersDefault)
            return RedactionPermissions(
                canRedactOwn = own >= redactionEvent,
                canRedactOthers = own >= redactionEvent && own >= redact,
                ownLevel = own,
                redactLevel = redact,
            )
        }
    }
}

/** An event as seen in `/messages` (only the envelope — encrypted content is never needed). */
data class HistoryEventSummary(
    val eventId: String,
    val sender: String,
    val type: String,
    val isState: Boolean,
    /** Already redacted (`unsigned.redacted_because`, or an empty content). */
    val isRedacted: Boolean,
    val timestamp: Long,
) {
    companion object {
        fun fromJson(event: JsonObject): HistoryEventSummary? {
            val eventId = event["event_id"].asString() ?: return null
            val sender = event["sender"].asString() ?: return null
            val type = event["type"].asString() ?: return null
            val unsigned = event["unsigned"].asObject()
            val content = event["content"].asObject()
            return HistoryEventSummary(
                eventId = eventId,
                sender = sender,
                type = type,
                isState = event.containsKey("state_key"),
                isRedacted = unsigned?.containsKey("redacted_because") == true || content.isNullOrEmpty(),
                timestamp = event["origin_server_ts"].asLong() ?: 0L,
            )
        }
    }
}

/** What "clear for everyone" will do in this room (shown truthfully in the confirmation dialog). */
data class RedactionScope(val ownMessages: Boolean, val others: Others) {
    sealed interface Others {
        /** Not a 1:1 chat: only own messages are deleted for everyone. */
        data object NotOneToOne : Others

        /** 1:1 chat and the power levels allow it: the other person's messages are deleted too. */
        data object Included : Others

        /** 1:1 chat but my power level is too low: only my messages. */
        data class NotPermitted(val ownLevel: Long, val requiredLevel: Long) : Others
    }

    val includesOthers: Boolean get() = others == Others.Included

    companion object {
        fun resolve(permissions: RedactionPermissions, isOneToOne: Boolean): RedactionScope {
            val others = when {
                !isOneToOne -> Others.NotOneToOne
                permissions.canRedactOthers -> Others.Included
                else -> Others.NotPermitted(permissions.ownLevel, permissions.redactLevel)
            }
            return RedactionScope(ownMessages = permissions.canRedactOwn, others = others)
        }
    }
}

object RedactionPlanner {
    const val BATCH_SIZE = 20
    private val skippedTypes = setOf("m.room.redaction")

    fun shouldRedact(event: HistoryEventSummary, ownUserId: String, scope: RedactionScope, cutoff: Long): Boolean {
        if (event.isState || event.isRedacted || event.type in skippedTypes || event.timestamp > cutoff) return false
        return if (event.sender == ownUserId) scope.ownMessages else scope.includesOthers
    }

    /** The event IDs to redact, in the order given (newest first from a backwards pagination), without duplicates. */
    fun plan(events: List<HistoryEventSummary>, ownUserId: String, scope: RedactionScope, cutoff: Long): List<String> {
        val seen = mutableSetOf<String>()
        return events.filter { shouldRedact(it, ownUserId, scope, cutoff) && seen.add(it.eventId) }.map { it.eventId }
    }

    fun batches(eventIds: List<String>, size: Int = BATCH_SIZE): List<List<String>> =
        if (size <= 0) listOf(eventIds) else eventIds.chunked(size)
}

data class HistoryRedactionProgress(val phase: Phase, val total: Int = 0, val done: Int = 0, val failed: Int = 0) {
    sealed interface Phase {
        data class Scanning(val seen: Int) : Phase
        data object Redacting : Phase
        data class WaitingForServer(val seconds: Int) : Phase
        data object Finished : Phase
    }

    val fraction: Double get() = if (total > 0) minOf(1.0, (done + failed).toDouble() / total) else 0.0
}

/** A persisted "for everyone" job. */
data class HistoryRedactionJob(val roomId: String, val cutoff: Long, val includeOthers: Boolean, val ownMessages: Boolean) {
    fun encoded(): String = PsstJson.stringify(
        PsstJson.obj("room_id" to roomId, "cutoff" to cutoff, "include_others" to includeOthers, "own_messages" to ownMessages)
    )

    companion object {
        fun decode(json: String?): HistoryRedactionJob? {
            val obj = PsstJson.obj(json) ?: return null
            return HistoryRedactionJob(
                roomId = obj["room_id"].asString() ?: return null,
                cutoff = obj["cutoff"].asLong() ?: return null,
                includeOthers = (obj["include_others"] as? JsonPrimitive)?.content == "true",
                ownMessages = (obj["own_messages"] as? JsonPrimitive)?.content != "false",
            )
        }
    }
}

data class HistoryMessagesPage(val events: List<HistoryEventSummary>, val end: String?) {
    companion object {
        fun parse(json: String?): HistoryMessagesPage? {
            val obj = PsstJson.obj(json) ?: return null
            val chunk = obj["chunk"].asArray()?.mapNotNull { it.asObject()?.let(HistoryEventSummary::fromJson) }.orEmpty()
            val rawChunk = obj["chunk"].asArray()
            return HistoryMessagesPage(chunk, if (rawChunk.isNullOrEmpty()) null else obj["end"].asString())
        }
    }
}

enum class HistoryRedactOutcome { REDACTED, NOT_FOUND, FORBIDDEN }

sealed class HistoryServerException(message: String) : Exception(message) {
    class NoSession : HistoryServerException("no session")
    class Http(val status: Int, val errcode: String?) : HistoryServerException("HTTP $status $errcode")
    class RateLimited(val retryAfterMs: Long) : HistoryServerException("rate limited")
    class Offline(cause: Throwable?) : HistoryServerException("offline: ${cause?.message}")
}

/** What the clear needs from the server (client-server API, mocks in tests). */
interface HistoryServer {
    suspend fun latestEvent(roomId: String): HistoryEventSummary?
    suspend fun roomMarker(roomId: String): HistoryClearedMarker?
    suspend fun setRoomMarker(roomId: String, marker: HistoryClearedMarker)
    suspend fun index(): HistoryClearedIndex
    suspend fun setIndex(index: HistoryClearedIndex)
    suspend fun messages(roomId: String, from: String?, limit: Int): HistoryMessagesPage
    suspend fun redact(roomId: String, eventId: String, transactionId: String): HistoryRedactOutcome
}

/** Where cutoffs are kept on this device (only moves forward) and where jobs are persisted. */
interface HistoryLocalStore {
    fun marker(roomId: String): HistoryClearedMarker?

    /** Returns true when the room's cutoff advanced. */
    fun apply(roomId: String, marker: HistoryClearedMarker): Boolean
    fun saveJob(job: HistoryRedactionJob)
    fun removeJob(roomId: String)
    fun pendingJobs(): List<HistoryRedactionJob>
}

class InMemoryHistoryLocalStore : HistoryLocalStore {
    private val cutoffs = mutableMapOf<String, HistoryClearedMarker>()
    private val jobs = mutableMapOf<String, HistoryRedactionJob>()

    @Synchronized override fun marker(roomId: String) = cutoffs[roomId]

    @Synchronized override fun apply(roomId: String, marker: HistoryClearedMarker): Boolean {
        val old = cutoffs[roomId]
        val merged = marker.merged(old)
        if (old != null && merged.clearedBeforeTimestamp <= old.clearedBeforeTimestamp) return false
        cutoffs[roomId] = merged
        return true
    }

    @Synchronized override fun saveJob(job: HistoryRedactionJob) {
        jobs[job.roomId] = job
    }

    @Synchronized override fun removeJob(roomId: String) {
        jobs.remove(roomId)
    }

    @Synchronized override fun pendingJobs() = jobs.values.toList()
}

class HistoryClearService(
    private val server: HistoryServer,
    private val ownUserId: String,
    private val store: HistoryLocalStore,
    private val batchPauseMs: Long = 1000,
    private val pageSize: Int = 100,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Only for me. Returns the marker that was set. */
    suspend fun clearForMe(roomId: String): HistoryClearedMarker {
        val latest = retrying { server.latestEvent(roomId) }
        val marker = HistoryClearedMarker(latest?.timestamp ?: now(), latest?.eventId)
        publish(roomId, marker)
        return marker
    }

    /** Writes the marker (room account data, then the index) and applies it locally. */
    suspend fun publish(roomId: String, marker: HistoryClearedMarker) {
        val existing = runCatchingNonCancel { server.roomMarker(roomId) }
        val merged = marker.merged(existing)
        retrying { server.setRoomMarker(roomId, merged) }
        store.apply(roomId, merged)
        // The index is only a hint for other devices: a failure here doesn't undo the clear.
        val index = runCatchingNonCancel { server.index() }
        val updated = index?.record(roomId, merged)
        if (updated != null) runCatchingNonCancel { retrying { server.setIndex(updated) } }
    }

    /** Reads the room's marker from the server (room opened) and applies it. Offline: what is stored stays. */
    suspend fun refresh(roomId: String): HistoryClearedMarker? {
        val marker = runCatchingNonCancel { server.roomMarker(roomId) } ?: return store.marker(roomId)
        store.apply(roomId, marker)
        return store.marker(roomId)
    }

    /** Reads the index (app start) and applies every entry. */
    suspend fun refreshIndex() {
        val index = runCatchingNonCancel { server.index() } ?: return
        for ((roomId, marker) in index.rooms) store.apply(roomId, marker)
    }

    /** Sets the marker, then redacts. */
    suspend fun clearForEveryone(roomId: String, scope: RedactionScope, progress: (HistoryRedactionProgress) -> Unit): HistoryRedactionProgress {
        val marker = clearForMe(roomId)
        val job = HistoryRedactionJob(roomId, marker.clearedBeforeTimestamp, scope.includesOthers, scope.ownMessages)
        store.saveJob(job)
        return run(job, progress)
    }

    /** Runs (or resumes) a job until every planned redaction was sent. */
    suspend fun run(job: HistoryRedactionJob, progress: (HistoryRedactionProgress) -> Unit): HistoryRedactionProgress {
        val scope = RedactionScope(job.ownMessages, if (job.includeOthers) RedactionScope.Others.Included else RedactionScope.Others.NotOneToOne)
        var state = HistoryRedactionProgress(HistoryRedactionProgress.Phase.Scanning(0))
        progress(state)
        val planned = mutableListOf<String>()
        val seenIds = mutableSetOf<String>()
        var seen = 0
        var from: String? = null
        do {
            val token = from
            val snapshot = state
            val page = retrying({ seconds -> progress(snapshot.copy(phase = HistoryRedactionProgress.Phase.WaitingForServer(seconds))) }) {
                server.messages(job.roomId, token, pageSize)
            }
            seen += page.events.size
            for (eventId in RedactionPlanner.plan(page.events, ownUserId, scope, job.cutoff)) {
                if (seenIds.add(eventId)) planned += eventId
            }
            state = state.copy(phase = HistoryRedactionProgress.Phase.Scanning(seen))
            progress(state)
            from = page.end
        } while (from != null)

        state = HistoryRedactionProgress(HistoryRedactionProgress.Phase.Redacting, total = planned.size)
        progress(state)
        for ((batchIndex, batch) in RedactionPlanner.batches(planned).withIndex()) {
            if (batchIndex > 0) sleep(batchPauseMs)
            for (eventId in batch) {
                val snapshot = state
                try {
                    val outcome = retrying({ seconds -> progress(snapshot.copy(phase = HistoryRedactionProgress.Phase.WaitingForServer(seconds))) }) {
                        server.redact(job.roomId, eventId, "psst-hc-" + UUID.randomUUID())
                    }
                    state = when (outcome) {
                        HistoryRedactOutcome.REDACTED, HistoryRedactOutcome.NOT_FOUND -> state.copy(done = state.done + 1)
                        HistoryRedactOutcome.FORBIDDEN -> state.copy(failed = state.failed + 1)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HistoryServerException.NoSession) {
                    throw e
                } catch (e: HistoryServerException.Offline) {
                    throw e
                } catch (_: Exception) {
                    state = state.copy(failed = state.failed + 1)
                }
                state = state.copy(phase = HistoryRedactionProgress.Phase.Redacting)
                progress(state)
            }
        }
        store.removeJob(job.roomId)
        state = state.copy(phase = HistoryRedactionProgress.Phase.Finished)
        progress(state)
        return state
    }

    /** Retries on HTTP 429 (waiting what the server asked for, at most 60 s per wait, up to 20 times). */
    private suspend fun <T> retrying(onWait: ((Int) -> Unit)? = null, operation: suspend () -> T): T {
        var attempts = 0
        while (true) {
            try {
                return operation()
            } catch (e: HistoryServerException.RateLimited) {
                attempts++
                if (attempts > 20) throw e
                val wait = minOf(e.retryAfterMs, 60_000)
                onWait?.invoke(((wait + 999) / 1000).toInt())
                sleep(wait)
            }
        }
    }

    private suspend fun <T> runCatchingNonCancel(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** `retry_after_ms` of a 429 body (5 s when absent). */
        fun retryAfter(body: String?): Long = PsstJson.obj(body)?.get("retry_after_ms").asLong()?.takeIf { it > 0 } ?: 5000
        fun errcode(body: String?): String? = PsstJson.obj(body)?.get("errcode").asString()
    }
}
