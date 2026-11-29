/*
 * PSST (R-2612): clear history — marker / index codec (iOS vectors), the cutoff filter, redaction planning and the clear
 * service against a fake server (429 retry, resume, batching).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.history.HistoryClearService
import io.element.android.libraries.psstl2b.history.HistoryClearedIndex
import io.element.android.libraries.psstl2b.history.HistoryClearedMarker
import io.element.android.libraries.psstl2b.history.HistoryCutoffFilter
import io.element.android.libraries.psstl2b.history.HistoryEventSummary
import io.element.android.libraries.psstl2b.history.HistoryMessagesPage
import io.element.android.libraries.psstl2b.history.HistoryRedactOutcome
import io.element.android.libraries.psstl2b.history.HistoryRedactionJob
import io.element.android.libraries.psstl2b.history.HistoryRedactionProgress
import io.element.android.libraries.psstl2b.history.HistoryServer
import io.element.android.libraries.psstl2b.history.HistoryServerException
import io.element.android.libraries.psstl2b.history.HistoryTimelineEntry
import io.element.android.libraries.psstl2b.history.InMemoryHistoryLocalStore
import io.element.android.libraries.psstl2b.history.RedactionPermissions
import io.element.android.libraries.psstl2b.history.RedactionPlanner
import io.element.android.libraries.psstl2b.history.RedactionScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class HistoryMarkerTest {
    @Test
    fun roundTripMatchesIos() {
        val marker = HistoryClearedMarker(1_800_000_000_123, "\$abc:psst.pro")
        assertThat(marker.json).isEqualTo("""{"cleared_before_event":"${'$'}abc:psst.pro","cleared_before_ts":1800000000123,"version":1}""")
        assertThat(HistoryClearedMarker.parse(marker.json)).isEqualTo(marker)
    }

    @Test
    fun lenientDecoding() {
        assertThat(HistoryClearedMarker.parse("""{"cleared_before_ts": 5}""")).isEqualTo(HistoryClearedMarker(5, null))
        assertThat(HistoryClearedMarker.parse("""{"version":1,"cleared_before_ts":"7"}""")?.clearedBeforeTimestamp).isEqualTo(7)
        assertThat(HistoryClearedMarker.parse("""{"version":2,"cleared_before_ts":9.0,"future":true}""")?.clearedBeforeTimestamp).isEqualTo(9)
        assertThat(HistoryClearedMarker.parse("""{"cleared_before_ts":9,"cleared_before_event":"x"}""")?.clearedBeforeEventId).isNull()
        assertThat(HistoryClearedMarker.parse("{}")).isNull()
        assertThat(HistoryClearedMarker.parse("not json")).isNull()
        assertThat(HistoryClearedMarker.parse(null)).isNull()
    }

    @Test
    fun noContentInTheMarker() {
        val keys = PsstJson.obj(HistoryClearedMarker(1, "\$e").json)!!.keys
        assertThat(keys).containsExactly("version", "cleared_before_ts", "cleared_before_event")
    }

    @Test
    fun cutoffOnlyMovesForward() {
        val old = HistoryClearedMarker(100, "\$a")
        val new = HistoryClearedMarker(200, "\$b")
        assertThat(old.merged(new)).isEqualTo(new)
        assertThat(new.merged(old)).isEqualTo(new)
        assertThat(new.merged(null)).isEqualTo(new)
    }

    @Test
    fun indexRoundTripAndLimit() {
        var index = HistoryClearedIndex()
        index = index.record("!a:psst.pro", HistoryClearedMarker(10, "\$x"))!!
        assertThat(index.record("!a:psst.pro", HistoryClearedMarker(5, null))).isNull()
        index = index.record("!b:psst.pro", HistoryClearedMarker(20, null))!!
        assertThat(HistoryClearedIndex.parse(index.json)).isEqualTo(index)
        assertThat(HistoryClearedIndex.parse("""{"rooms":{"notaroom":{"cleared_before_ts":1},"!c:x":{"cleared_before_ts":2}}}""").rooms.keys)
            .containsExactly("!c:x")
        var big = HistoryClearedIndex()
        for (i in 0 until HistoryClearedIndex.MAXIMUM_ROOMS + 50) {
            big = big.record("!r$i:psst.pro", HistoryClearedMarker(i.toLong(), "\$e$i:psst.pro"))!!
        }
        val parsed = HistoryClearedIndex.parse(big.json)
        assertThat(parsed.rooms).hasSize(HistoryClearedIndex.MAXIMUM_ROOMS)
        assertThat(parsed.rooms["!r0:psst.pro"]).isNull()
        assertThat(big.json.toByteArray().size).isLessThan(64 * 1024)
    }

    @Test
    fun localStoreAppliesOnlyNewer() {
        val store = InMemoryHistoryLocalStore()
        assertThat(store.apply("!r", HistoryClearedMarker(100, null))).isTrue()
        assertThat(store.apply("!r", HistoryClearedMarker(50, null))).isFalse()
        assertThat(store.apply("!r", HistoryClearedMarker(100, null))).isFalse()
        assertThat(store.apply("!r", HistoryClearedMarker(150, "\$x"))).isTrue()
        assertThat(store.marker("!r")?.clearedBeforeTimestamp).isEqualTo(150)
    }

    @Test
    fun jobRoundTrip() {
        val job = HistoryRedactionJob("!r:psst.pro", 123, includeOthers = true, ownMessages = false)
        assertThat(HistoryRedactionJob.decode(job.encoded())).isEqualTo(job)
    }
}

class HistoryCutoffFilterTest {
    private val marker = HistoryClearedMarker(1_000_000, "\$cut")
    private fun at(ms: Long, id: String? = null) = HistoryTimelineEntry.Event(ms, id)

    @Test
    fun hidesEverythingUpToTheCutoff() {
        val entries = listOf(
            HistoryTimelineEntry.Other, HistoryTimelineEntry.DayDivider, at(500_000, "\$a"), at(1_000_000, "\$cut"),
            HistoryTimelineEntry.ReadMarker, HistoryTimelineEntry.DayDivider, at(1_000_001, "\$new"), at(2_000_000, null),
        )
        assertThat(HistoryCutoffFilter.visibleIndices(entries, marker)).containsExactly(0, 4, 5, 6, 7).inOrder()
        assertThat(HistoryCutoffFilter.reachesCutoff(entries, marker)).isTrue()
    }

    @Test
    fun eventIdMatchHidesEvenWithSkewedTimestamp() {
        assertThat(HistoryCutoffFilter.visibleIndices(listOf(at(5_000_000, "\$cut"), at(5_000_001, "\$x")), marker)).containsExactly(1)
    }

    @Test
    fun nextMillisecondIsVisible() {
        val m = HistoryClearedMarker(1_799_999_999_999, null)
        assertThat(m.hides(1_800_000_000_000, null)).isFalse()
        assertThat(m.hides(1_799_999_999_999, null)).isTrue()
    }

    @Test
    fun readMarkerBeforeHiddenEventIsDropped() {
        val entries = listOf(HistoryTimelineEntry.ReadMarker, at(10, "\$a"), at(2_000_000, "\$b"))
        assertThat(HistoryCutoffFilter.visibleIndices(entries, marker)).containsExactly(2)
    }

    @Test
    fun noMarkerKeepsEverything() {
        val entries = listOf(HistoryTimelineEntry.DayDivider, at(1), HistoryTimelineEntry.ReadMarker)
        assertThat(HistoryCutoffFilter.visibleIndices(entries, null)).containsExactly(0, 1, 2).inOrder()
        assertThat(HistoryCutoffFilter.reachesCutoff(entries, null)).isFalse()
        assertThat(HistoryCutoffFilter.reachesCutoff(listOf(at(2_000_000)), marker)).isFalse()
    }

    @Test
    fun roomListPreview() {
        assertThat(HistoryCutoffFilter.hidesPreview(999_000, marker)).isTrue()
        assertThat(HistoryCutoffFilter.hidesPreview(1_001_000, marker)).isFalse()
        assertThat(HistoryCutoffFilter.hidesPreview(null, marker)).isFalse()
        assertThat(HistoryCutoffFilter.hidesPreview(1_000, null)).isFalse()
    }
}

class RedactionTest {
    private val me = "@ja:psst.pro"

    @Test
    fun trustedPrivateChatBothAdmins() {
        val p = RedactionPermissions.fromPowerLevels("""{"users":{"$me":100,"@mama:psst.pro":100},"redact":50,"events_default":0}""", me)
        assertThat(p.canRedactOwn && p.canRedactOthers).isTrue()
        assertThat(RedactionScope.resolve(p, isOneToOne = true).others).isEqualTo(RedactionScope.Others.Included)
    }

    @Test
    fun plainMemberCanOnlyRedactOwn() {
        val p = RedactionPermissions.fromPowerLevels("""{"users":{"@mama:psst.pro":100},"users_default":0}""", me)
        assertThat(p.canRedactOwn).isTrue()
        assertThat(p.canRedactOthers).isFalse()
        assertThat(RedactionScope.resolve(p, true).others).isEqualTo(RedactionScope.Others.NotPermitted(0, 50))
    }

    @Test
    fun customLevels() {
        assertThat(RedactionPermissions.fromPowerLevels("""{"redact":0}""", me).canRedactOthers).isTrue()
        val strict = RedactionPermissions.fromPowerLevels("""{"events":{"m.room.redaction":10}}""", me)
        assertThat(strict.canRedactOwn || strict.canRedactOthers).isFalse()
        assertThat(RedactionScope.resolve(strict, true).ownMessages).isFalse()
        assertThat(RedactionPermissions.fromPowerLevels("""{"events_default":"20","users_default":10}""", me).canRedactOwn).isFalse()
        assertThat(RedactionPermissions.fromPowerLevels("""{"users_default":50}""", me).canRedactOthers).isTrue()
    }

    @Test
    fun roomV12CreatorAndNoPowerLevels() {
        assertThat(RedactionPermissions.fromPowerLevels("""{"users":{},"redact":100}""", me, setOf(me)).canRedactOthers).isTrue()
        assertThat(RedactionPermissions.fromPowerLevels(null, me, setOf(me)).canRedactOthers).isTrue()
        assertThat(RedactionPermissions.fromPowerLevels(null, me).canRedactOthers).isFalse()
    }

    @Test
    fun groupsNeverIncludeOthers() {
        val admin = RedactionPermissions(true, true, 100, 50)
        assertThat(RedactionScope.resolve(admin, false).others).isEqualTo(RedactionScope.Others.NotOneToOne)
        assertThat(RedactionScope.resolve(admin, false).includesOthers).isFalse()
    }

    private fun event(id: String, sender: String, type: String = "m.room.encrypted", state: Boolean = false, redacted: Boolean = false, ts: Long = 10) =
        HistoryEventSummary(id, sender, type, state, redacted, ts)

    private val events = listOf(
        event("\$new", me, ts = 999),
        event("\$mine", me), event("\$theirs", "@mama:psst.pro"), event("\$member", me, type = "m.room.member", state = true),
        event("\$redaction", me, type = "m.room.redaction"), event("\$gone", "@mama:psst.pro", redacted = true),
        event("\$reaction", "@mama:psst.pro", type = "m.reaction"), event("\$mine", me),
    )

    @Test
    fun planning() {
        assertThat(RedactionPlanner.plan(events, me, RedactionScope(true, RedactionScope.Others.NotPermitted(0, 50)), 100)).containsExactly("\$mine")
        assertThat(RedactionPlanner.plan(events, me, RedactionScope(true, RedactionScope.Others.Included), 100))
            .containsExactly("\$mine", "\$theirs", "\$reaction").inOrder()
        assertThat(RedactionPlanner.plan(events, me, RedactionScope(false, RedactionScope.Others.NotOneToOne), 100)).isEmpty()
    }

    @Test
    fun batching() {
        val ids = (0 until 45).map { "\$e$it" }
        val batches = RedactionPlanner.batches(ids, 20)
        assertThat(batches.map { it.size }).containsExactly(20, 20, 5).inOrder()
        assertThat(batches.flatten()).isEqualTo(ids)
        assertThat(RedactionPlanner.batches(emptyList(), 20)).isEmpty()
    }

    @Test
    fun parsesMessagesChunk() {
        val json = """{"chunk":[
            {"event_id":"${'$'}x","sender":"$me","type":"m.room.encrypted","origin_server_ts":1800000000000,"content":{"algorithm":"m.megolm.v1.aes-sha2","ciphertext":"…"}},
            {"event_id":"${'$'}y","sender":"$me","type":"m.room.encrypted","origin_server_ts":1,"content":{},"unsigned":{"redacted_because":{"type":"m.room.redaction"}}},
            {"event_id":"${'$'}z","sender":"$me","type":"m.room.name","state_key":"","content":{"name":"x"}},
            {"sender":"$me"}],"end":"t2"}"""
        val page = HistoryMessagesPage.parse(json)!!
        assertThat(page.events[0]).isEqualTo(HistoryEventSummary("\$x", me, "m.room.encrypted", false, false, 1_800_000_000_000))
        assertThat(page.events[1].isRedacted).isTrue()
        assertThat(page.events[2].isState).isTrue()
        assertThat(page.events).hasSize(3)
        assertThat(page.end).isEqualTo("t2")
        assertThat(HistoryMessagesPage.parse("""{"chunk":[],"end":"t3"}""")!!.end).isNull()
    }
}

private class FakeHistoryServer(val me: String) : HistoryServer {
    val roomMarkers = mutableMapOf<String, HistoryClearedMarker>()
    var index = HistoryClearedIndex()
    val events = mutableListOf<HistoryEventSummary>() // newest first
    val redacted = mutableListOf<String>()
    var rateLimitOnce = true
    var forbidden = setOf<String>()

    override suspend fun latestEvent(roomId: String) = events.firstOrNull()
    override suspend fun roomMarker(roomId: String) = roomMarkers[roomId]
    override suspend fun setRoomMarker(roomId: String, marker: HistoryClearedMarker) {
        roomMarkers[roomId] = marker
    }

    override suspend fun index() = index
    override suspend fun setIndex(index: HistoryClearedIndex) {
        this.index = index
    }

    override suspend fun messages(roomId: String, from: String?, limit: Int): HistoryMessagesPage {
        val start = from?.toInt() ?: 0
        val page = events.drop(start).take(limit)
        return HistoryMessagesPage(page, if (start + limit < events.size) (start + limit).toString() else null)
    }

    override suspend fun redact(roomId: String, eventId: String, transactionId: String): HistoryRedactOutcome {
        if (rateLimitOnce) {
            rateLimitOnce = false
            throw HistoryServerException.RateLimited(1_500)
        }
        if (eventId in forbidden) return HistoryRedactOutcome.FORBIDDEN
        redacted += eventId
        return HistoryRedactOutcome.REDACTED
    }
}

class HistoryClearServiceTest {
    private val me = "@ja:psst.pro"

    @Test
    fun clearForMeSetsMarkerIndexAndLocalCutoff() = runTest {
        val server = FakeHistoryServer(me)
        server.events += HistoryEventSummary("\$latest", "@b:psst.pro", "m.room.encrypted", false, false, 5_000)
        val store = InMemoryHistoryLocalStore()
        val service = HistoryClearService(server, me, store, sleep = {})
        val marker = service.clearForMe("!r:psst.pro")
        assertThat(marker).isEqualTo(HistoryClearedMarker(5_000, "\$latest"))
        assertThat(server.roomMarkers["!r:psst.pro"]).isEqualTo(marker)
        assertThat(server.index.rooms["!r:psst.pro"]).isEqualTo(marker)
        assertThat(store.marker("!r:psst.pro")).isEqualTo(marker)
    }

    @Test
    fun anotherDevicesMarkerIsHonoured() = runTest {
        val server = FakeHistoryServer(me)
        server.roomMarkers["!r:psst.pro"] = HistoryClearedMarker(9_000, "\$x")
        server.index = HistoryClearedIndex(mapOf("!o:psst.pro" to HistoryClearedMarker(3, null)))
        val store = InMemoryHistoryLocalStore()
        val service = HistoryClearService(server, me, store, sleep = {})
        service.refreshIndex()
        assertThat(store.marker("!o:psst.pro")?.clearedBeforeTimestamp).isEqualTo(3)
        assertThat(service.refresh("!r:psst.pro")?.clearedBeforeTimestamp).isEqualTo(9_000)
    }

    @Test
    fun clearForEveryoneRedactsInBatchesWaitsOn429AndFinishes() = runTest {
        val server = FakeHistoryServer(me)
        for (i in 45 downTo 1) server.events += HistoryEventSummary("\$e$i", if (i % 2 == 0) me else "@b:psst.pro", "m.room.encrypted", false, false, i.toLong())
        server.forbidden = setOf("\$e3")
        val sleeps = mutableListOf<Long>()
        val store = InMemoryHistoryLocalStore()
        val service = HistoryClearService(server, me, store, batchPauseMs = 1000, pageSize = 10, sleep = { sleeps += it })
        val phases = mutableListOf<HistoryRedactionProgress.Phase>()
        val result = service.clearForEveryone("!r:psst.pro", RedactionScope(true, RedactionScope.Others.Included)) { phases += it.phase }
        assertThat(result.total).isEqualTo(45)
        assertThat(result.done).isEqualTo(44)
        assertThat(result.failed).isEqualTo(1)
        assertThat(result.phase).isEqualTo(HistoryRedactionProgress.Phase.Finished)
        assertThat(sleeps).containsExactly(1_500L, 1_000L, 1_000L).inOrder() // 429 wait, then the pauses between 3 batches
        assertThat(phases).contains(HistoryRedactionProgress.Phase.WaitingForServer(2))
        assertThat(store.pendingJobs()).isEmpty()
        assertThat(server.redacted.first()).isEqualTo("\$e45") // newest first
    }

    @Test
    fun ownOnlyScopeLeavesTheOtherSide() = runTest {
        val server = FakeHistoryServer(me)
        server.rateLimitOnce = false
        server.events += HistoryEventSummary("\$theirs", "@b:psst.pro", "m.room.encrypted", false, false, 2)
        server.events += HistoryEventSummary("\$mine", me, "m.room.encrypted", false, false, 1)
        val service = HistoryClearService(server, me, InMemoryHistoryLocalStore(), sleep = {})
        service.clearForEveryone("!r:psst.pro", RedactionScope(true, RedactionScope.Others.NotPermitted(0, 50))) {}
        assertThat(server.redacted).containsExactly("\$mine")
    }

    @Test
    fun retryAfterParsing() {
        assertThat(HistoryClearService.retryAfter("""{"errcode":"M_LIMIT_EXCEEDED","retry_after_ms":2500}""")).isEqualTo(2500)
        assertThat(HistoryClearService.retryAfter("{}")).isEqualTo(5000)
        assertThat(HistoryClearService.errcode("""{"errcode":"M_FORBIDDEN"}""")).isEqualTo("M_FORBIDDEN")
    }
}
