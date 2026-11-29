/*
 * PSST (R-2612, L2-18): the client-server API calls of "clear history" (the Rust SDK bindings have neither custom room
 * account data nor per-room cache clearing — same as iOS):
 *   GET/PUT /user/{userId}/rooms/{roomId}/account_data/eu.macet.psst.history_cleared
 *   GET/PUT /user/{userId}/account_data/eu.macet.psst.history_cleared_index
 *   GET     /rooms/{roomId}/messages?dir=b   (envelopes only — encrypted content is never decrypted for this)
 *   PUT     /rooms/{roomId}/redact/{eventId}/{txnId}
 * Plus the local store of the cutoffs (SharedPreferences: only timestamps and event IDs, never content).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.history

import android.content.Context
import io.element.android.features.psstl2b.impl.http.PsstHttp
import io.element.android.libraries.matrix.api.room.psst.PsstCredentials
import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.history.HistoryClearService
import io.element.android.libraries.psstl2b.history.HistoryClearedIndex
import io.element.android.libraries.psstl2b.history.HistoryClearedMarker
import io.element.android.libraries.psstl2b.history.HistoryEventSummary
import io.element.android.libraries.psstl2b.history.HistoryLocalStore
import io.element.android.libraries.psstl2b.history.HistoryMessagesPage
import io.element.android.libraries.psstl2b.history.HistoryRedactOutcome
import io.element.android.libraries.psstl2b.history.HistoryRedactionJob
import io.element.android.libraries.psstl2b.history.HistoryServer
import io.element.android.libraries.psstl2b.history.HistoryServerException
import io.element.android.libraries.psstl2b.schedule.DelayedEventsApi.segment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

class MatrixHistoryServer(private val credentials: () -> PsstCredentials?) : HistoryServer {
    private fun session() = credentials() ?: throw HistoryServerException.NoSession()

    private suspend fun call(method: String, path: String, query: String? = null, body: String? = null): Pair<Int, String?> {
        val session = session()
        val response = try {
            PsstHttp.request(PsstHttp.homeserverUrl(session, path, query), session.accessToken, method, body)
        } catch (e: IOException) {
            throw HistoryServerException.Offline(e)
        }
        if (response.status == 429) throw HistoryServerException.RateLimited(HistoryClearService.retryAfter(response.body))
        return response.status to response.body
    }

    private fun roomAccountDataPath(roomId: String) =
        "/_matrix/client/v3/user/${segment(session().userId)}/rooms/${segment(roomId)}/account_data/${segment(HistoryClearedMarker.EVENT_TYPE)}"

    private fun indexPath() = "/_matrix/client/v3/user/${segment(session().userId)}/account_data/${segment(HistoryClearedIndex.EVENT_TYPE)}"

    override suspend fun latestEvent(roomId: String): HistoryEventSummary? = messages(roomId, null, 1).events.firstOrNull()

    override suspend fun roomMarker(roomId: String): HistoryClearedMarker? {
        val (status, body) = call("GET", roomAccountDataPath(roomId))
        return when (status) {
            200 -> HistoryClearedMarker.parse(body)
            404 -> null
            else -> throw HistoryServerException.Http(status, HistoryClearService.errcode(body))
        }
    }

    override suspend fun setRoomMarker(roomId: String, marker: HistoryClearedMarker) {
        val (status, body) = call("PUT", roomAccountDataPath(roomId), body = marker.json)
        if (status != 200) throw HistoryServerException.Http(status, HistoryClearService.errcode(body))
    }

    override suspend fun index(): HistoryClearedIndex {
        val (status, body) = call("GET", indexPath())
        return when (status) {
            200 -> HistoryClearedIndex.parse(body)
            404 -> HistoryClearedIndex()
            else -> throw HistoryServerException.Http(status, HistoryClearService.errcode(body))
        }
    }

    override suspend fun setIndex(index: HistoryClearedIndex) {
        val (status, body) = call("PUT", indexPath(), body = index.json)
        if (status != 200) throw HistoryServerException.Http(status, HistoryClearService.errcode(body))
    }

    override suspend fun messages(roomId: String, from: String?, limit: Int): HistoryMessagesPage {
        val query = buildString {
            append("dir=b&limit=$limit")
            if (from != null) append("&from=").append(io.element.android.libraries.psstl2b.schedule.DelayedEventsApi.queryValue(from))
        }
        val (status, body) = call("GET", "/_matrix/client/v3/rooms/${segment(roomId)}/messages", query)
        if (status != 200) throw HistoryServerException.Http(status, HistoryClearService.errcode(body))
        return HistoryMessagesPage.parse(body) ?: throw HistoryServerException.Http(status, "invalid response")
    }

    override suspend fun redact(roomId: String, eventId: String, transactionId: String): HistoryRedactOutcome {
        val (status, body) = call("PUT", "/_matrix/client/v3/rooms/${segment(roomId)}/redact/${segment(eventId)}/${segment(transactionId)}", body = "{}")
        return when (status) {
            200 -> HistoryRedactOutcome.REDACTED
            404 -> HistoryRedactOutcome.NOT_FOUND
            403 -> HistoryRedactOutcome.FORBIDDEN
            else -> throw HistoryServerException.Http(status, HistoryClearService.errcode(body))
        }
    }

    /** `m.room.power_levels` content (for the levels shown in the dialog), null when unreadable. */
    suspend fun powerLevels(roomId: String): String? = runCatching {
        val (status, body) = call("GET", "/_matrix/client/v3/rooms/${segment(roomId)}/state/m.room.power_levels/")
        if (status == 200) body else null
    }.getOrNull()
}

/** The cutoffs known on this phone (only move forward) and the pending "for everyone" jobs, per session. */
class PrefsHistoryLocalStore(context: Context, sessionKey: String) : HistoryLocalStore {
    private val prefs = context.getSharedPreferences("psst_history_$sessionKey", Context.MODE_PRIVATE)
    private val cutoffsFlow = MutableStateFlow(load())
    val cutoffs: StateFlow<Map<String, HistoryClearedMarker>> = cutoffsFlow.asStateFlow()

    /** Called when a room's cutoff advanced (the app drops its local copies there: search index rows). */
    var onAdvance: ((String, HistoryClearedMarker) -> Unit)? = null

    private fun load(): Map<String, HistoryClearedMarker> {
        val obj = PsstJson.obj(prefs.getString(KEY_CUTOFFS, null)) ?: return emptyMap()
        return obj.mapNotNull { (roomId, value) -> HistoryClearedMarker.fromObject(value.asObject())?.let { roomId to it } }.toMap()
    }

    override fun marker(roomId: String): HistoryClearedMarker? = cutoffsFlow.value[roomId]

    @Synchronized
    override fun apply(roomId: String, marker: HistoryClearedMarker): Boolean {
        val old = cutoffsFlow.value[roomId]
        val merged = marker.merged(old)
        if (old != null && merged.clearedBeforeTimestamp <= old.clearedBeforeTimestamp) return false
        val next = cutoffsFlow.value + (roomId to merged)
        prefs.edit().putString(KEY_CUTOFFS, PsstJson.stringify(kotlinx.serialization.json.JsonObject(next.mapValues { it.value.toJsonObject() }))).apply()
        cutoffsFlow.value = next
        onAdvance?.invoke(roomId, merged)
        return true
    }

    override fun saveJob(job: HistoryRedactionJob) {
        prefs.edit().putString(KEY_JOB_PREFIX + job.roomId, job.encoded()).apply()
    }

    override fun removeJob(roomId: String) {
        prefs.edit().remove(KEY_JOB_PREFIX + roomId).apply()
    }

    override fun pendingJobs(): List<HistoryRedactionJob> =
        prefs.all.filterKeys { it.startsWith(KEY_JOB_PREFIX) }.values.mapNotNull { HistoryRedactionJob.decode(it as? String) }

    private companion object {
        const val KEY_CUTOFFS = "cutoffs"
        const val KEY_JOB_PREFIX = "job|"
    }
}
