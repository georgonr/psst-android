/*
 * PSST (R-2612): scheduled messages — the scheduling math (DST, month ends), the MSC4140 parsing and the engine against
 * a fake delayed-events server (device and server mode), ported from the iOS PsstTools tests.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2b.schedule.DelayedEventInfo
import io.element.android.libraries.psstl2b.schedule.DelayedEventsApi
import io.element.android.libraries.psstl2b.schedule.DelayedEventsClient
import io.element.android.libraries.psstl2b.schedule.DelayedEventsResult
import io.element.android.libraries.psstl2b.schedule.InMemoryScheduledMessageStore
import io.element.android.libraries.psstl2b.schedule.MatrixErrorBody
import io.element.android.libraries.psstl2b.schedule.RoomEncryption
import io.element.android.libraries.psstl2b.schedule.ScheduleException
import io.element.android.libraries.psstl2b.schedule.ScheduleMath
import io.element.android.libraries.psstl2b.schedule.ScheduleMode
import io.element.android.libraries.psstl2b.schedule.ScheduleModeResolver
import io.element.android.libraries.psstl2b.schedule.ScheduleNotifier
import io.element.android.libraries.psstl2b.schedule.ScheduleProblem
import io.element.android.libraries.psstl2b.schedule.ScheduleRepeat
import io.element.android.libraries.psstl2b.schedule.ScheduledMessage
import io.element.android.libraries.psstl2b.schedule.ScheduledMessagesEngine
import io.element.android.libraries.psstl2b.schedule.ServerDelay
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

private val BRATISLAVA: ZoneId = ZoneId.of("Europe/Bratislava")

private fun date(y: Int, m: Int, d: Int, h: Int = 9, min: Int = 0): Long =
    LocalDateTime.of(y, m, d, h, min).atZone(BRATISLAVA).toInstant().toEpochMilli()

private fun wall(ms: Long): ZonedDateTime = Instant.ofEpochMilli(ms).atZone(BRATISLAVA)

class ScheduleMathTest {
    @Test
    fun dailyKeepsLocalTimeAcrossSpringForward() {
        val anchor = date(2026, 3, 27, 9)
        val all = (0 until 5).mapNotNull { ScheduleMath.occurrence(it, anchor, ScheduleRepeat.DAILY, BRATISLAVA) }
        assertThat(all.map { wall(it).hour }).containsExactly(9, 9, 9, 9, 9)
        assertThat(all.map { wall(it).dayOfMonth }).containsExactly(27, 28, 29, 30, 31).inOrder()
        assertThat(all[2] - all[1]).isEqualTo(23 * 3_600_000L)
    }

    @Test
    fun dailyKeepsLocalTimeAcrossFallBack() {
        val anchor = date(2026, 10, 24, 21, 30)
        val next = ScheduleMath.occurrence(1, anchor, ScheduleRepeat.DAILY, BRATISLAVA)!!
        assertThat(wall(next).hour).isEqualTo(21)
        assertThat(wall(next).minute).isEqualTo(30)
        assertThat(wall(next).dayOfMonth).isEqualTo(25)
        assertThat(next - anchor).isEqualTo(25 * 3_600_000L)
    }

    @Test
    fun weeklyAcrossDst() {
        val next = ScheduleMath.occurrence(1, date(2026, 3, 22, 7, 15), ScheduleRepeat.WEEKLY, BRATISLAVA)!!
        assertThat(wall(next).toLocalDateTime()).isEqualTo(LocalDateTime.of(2026, 3, 29, 7, 15))
    }

    @Test
    fun monthlyClampsToMonthEndWithoutDrift() {
        val anchor = date(2027, 1, 31, 8)
        val days = (0 until 5).mapNotNull { ScheduleMath.occurrence(it, anchor, ScheduleRepeat.MONTHLY, BRATISLAVA) }.map(::wall)
        assertThat(days.map { it.monthValue }).containsExactly(1, 2, 3, 4, 5).inOrder()
        assertThat(days.map { it.dayOfMonth }).containsExactly(31, 28, 31, 30, 31).inOrder()
        assertThat(days.all { it.hour == 8 }).isTrue()
    }

    @Test
    fun monthlyLeapYear() {
        assertThat(wall(ScheduleMath.occurrence(1, date(2028, 1, 30, 12), ScheduleRepeat.MONTHLY, BRATISLAVA)!!).dayOfMonth).isEqualTo(29)
        val yearLater = wall(ScheduleMath.occurrence(12, date(2028, 2, 29, 12), ScheduleRepeat.MONTHLY, BRATISLAVA)!!)
        assertThat(yearLater.monthValue to yearLater.dayOfMonth).isEqualTo(2 to 28)
    }

    @Test
    fun oneOffHasOnlyTheAnchor() {
        val anchor = date(2026, 12, 24, 18)
        assertThat(ScheduleMath.occurrence(0, anchor, ScheduleRepeat.NEVER, BRATISLAVA)).isEqualTo(anchor)
        assertThat(ScheduleMath.occurrence(1, anchor, ScheduleRepeat.NEVER, BRATISLAVA)).isNull()
        assertThat(ScheduleMath.next(anchor, anchor, ScheduleRepeat.NEVER, BRATISLAVA)).isNull()
        assertThat(ScheduleMath.next(anchor - 1, anchor, ScheduleRepeat.NEVER, BRATISLAVA)?.index).isEqualTo(0)
    }

    @Test
    fun nextAfterFindsTheFirstFutureOccurrence() {
        val anchor = date(2026, 1, 1, 9)
        val next = ScheduleMath.next(date(2026, 6, 15, 10), anchor, ScheduleRepeat.DAILY, BRATISLAVA)!!
        assertThat(wall(next.timeMs).toLocalDateTime()).isEqualTo(LocalDateTime.of(2026, 6, 16, 9, 0))
        assertThat(ScheduleMath.occurrence(next.index, anchor, ScheduleRepeat.DAILY, BRATISLAVA)).isEqualTo(next.timeMs)
        val monthly = ScheduleMath.next(date(2026, 3, 31, 9), date(2026, 1, 31, 9), ScheduleRepeat.MONTHLY, BRATISLAVA)!!
        assertThat(wall(monthly.timeMs).monthValue).isEqualTo(4)
        assertThat(wall(monthly.timeMs).dayOfMonth).isEqualTo(30)
        assertThat(monthly.index).isEqualTo(3)
    }

    @Test
    fun occurrencesRespectLimitAndHorizon() {
        val anchor = date(2026, 1, 5, 9)
        val list = ScheduleMath.occurrences(2, 10, date(2026, 2, 10, 0), anchor, ScheduleRepeat.WEEKLY, BRATISLAVA)
        assertThat(list.map { it.index }).containsExactly(2, 3, 4, 5).inOrder()
        assertThat(ScheduleMath.occurrences(0, 3, Long.MAX_VALUE, anchor, ScheduleRepeat.DAILY, BRATISLAVA)).hasSize(3)
    }

    @Test
    fun modeNeverUsesTheServerForEncryptedOrUnknownRooms() {
        assertThat(ScheduleModeResolver.mode(RoomEncryption.ENCRYPTED, true)).isEqualTo(ScheduleMode.DEVICE)
        assertThat(ScheduleModeResolver.mode(RoomEncryption.UNKNOWN, true)).isEqualTo(ScheduleMode.DEVICE)
        assertThat(ScheduleModeResolver.mode(RoomEncryption.NOT_ENCRYPTED, false)).isEqualTo(ScheduleMode.DEVICE)
        assertThat(ScheduleModeResolver.mode(RoomEncryption.NOT_ENCRYPTED, true)).isEqualTo(ScheduleMode.SERVER)
    }

    @Test
    fun storeListRoundTripAndCorruptFile() {
        val message = ScheduledMessage(
            accountId = "@a:psst.pro", roomId = "!r:psst.pro", roomName = "R", body = "neskôr", anchorMs = 1_900_000_000_000,
            repeat = ScheduleRepeat.DAILY, mode = ScheduleMode.SERVER, serverDelays = listOf(ServerDelay("d1", 0, 1_900_000_000_000)),
            createdAtMs = 1_800_000_000_000, problem = ScheduleProblem.SERVER_REJECTED,
        )
        assertThat(ScheduledMessage.decodeList(ScheduledMessage.encodeList(listOf(message)))).containsExactly(message)
        assertThat(ScheduledMessage.decodeList("not json")).isNull()
        assertThat(ScheduledMessage.decodeList(null)).isEmpty()
    }
}

class DelayedEventsApiTest {
    @Test
    fun paths() {
        assertThat(DelayedEventsApi.sendPath("!abc:psst.pro", "t/1")).isEqualTo("/_matrix/client/v3/rooms/!abc:psst.pro/send/m.room.message/t%2F1")
        assertThat(DelayedEventsApi.updatePath("syd_1")).isEqualTo("/_matrix/client/unstable/org.matrix.msc4140/delayed_events/syd_1")
        assertThat(DelayedEventsApi.textContent("Ahoj ľudia")).isEqualTo("""{"body":"Ahoj ľudia","msgtype":"m.text"}""")
        assertThat(DelayedEventsApi.updateBody("cancel")).isEqualTo("""{"action":"cancel"}""")
    }

    @Test
    fun parsing() {
        assertThat(DelayedEventsApi.parseDelayId("""{"delay_id":"syd_abc"}""")).isEqualTo("syd_abc")
        assertThat(DelayedEventsApi.parseDelayId("{}")).isNull()
        assertThat(DelayedEventsApi.parseDelayId("x")).isNull()
        val (events, next) = DelayedEventsApi.parseList(
            """{"delayed_events":[{"delay_id":"d1","room_id":"!r:psst.pro","type":"m.room.message","delay":60000,"running_since":1700000000000,"content":{"body":"x"}},{"room_id":"no id"}],"next_batch":"n2"}"""
        )!!
        assertThat(events).containsExactly(DelayedEventInfo("d1", "!r:psst.pro", "m.room.message", 60_000, 1_700_000_000_000))
        assertThat(events[0].dueMs).isEqualTo(1_700_000_060_000)
        assertThat(next).isEqualTo("n2")
        val (newer, none) = DelayedEventsApi.parseList("""{"scheduled":[{"delay_id":"d2"}]}""")!!
        assertThat(newer.map { it.delayId }).containsExactly("d2")
        assertThat(none).isNull()
    }

    @Test
    fun versionsSupportAndErrors() {
        assertThat(DelayedEventsApi.supportsDelayedEvents("""{"versions":["v1.11"],"unstable_features":{"org.matrix.msc4140":true}}""")).isTrue()
        assertThat(DelayedEventsApi.supportsDelayedEvents("""{"unstable_features":{"org.matrix.msc4140":false}}""")).isFalse()
        assertThat(DelayedEventsApi.supportsDelayedEvents("""{"versions":[]}""")).isFalse()
        val error = MatrixErrorBody.parse(400, """{"errcode":"M_MAX_DELAY_EXCEEDED","error":"too long"}""")
        assertThat(error).isEqualTo(MatrixErrorBody(400, "M_MAX_DELAY_EXCEEDED", "too long"))
    }
}

private class FakeDelayedServer : DelayedEventsClient {
    val waiting = mutableListOf<String>()
    val sends = mutableListOf<Pair<String, Long>>()
    val updates = mutableListOf<Pair<String, String>>()
    var counter = 0
    var rejectSends = false
    override suspend fun isSupported() = true
    override suspend fun send(roomId: String, body: String, delayMs: Long): DelayedEventsResult<String> {
        if (rejectSends) return DelayedEventsResult.ServerError(MatrixErrorBody(400, "M_MAX_DELAY_EXCEEDED", null))
        sends += body to delayMs
        val id = "d${++counter}"
        waiting += id
        return DelayedEventsResult.Success(id)
    }

    override suspend fun list() = DelayedEventsResult.Success(waiting.map { DelayedEventInfo(it, null, null, null, null) })
    override suspend fun update(delayId: String, action: String): DelayedEventsResult<Unit> {
        updates += delayId to action
        waiting.remove(delayId)
        return DelayedEventsResult.Success(Unit)
    }
}

private class RecordingNotifier : ScheduleNotifier {
    val scheduled = mutableMapOf<String, Long>()
    val cancelled = mutableListOf<String>()
    override fun schedule(id: String, atMs: Long) {
        scheduled[id] = atMs
    }

    override fun cancel(id: String) {
        cancelled += id
        scheduled.remove(id)
    }
}

class ScheduleEngineTest {
    private val account = "@ja:psst.pro"

    @Test
    fun deviceModeSendsWhenDueAndAdvancesRepeats() = runTest {
        var now = date(2026, 3, 27, 8)
        val notifier = RecordingNotifier()
        val sent = mutableListOf<String>()
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), null, notifier, { BRATISLAVA }, { now }) { _, body -> sent += body; true }
        val message = engine.schedule("!r", "R", "Dobré ráno", date(2026, 3, 27, 9), ScheduleRepeat.DAILY, ScheduleMode.DEVICE).getOrThrow()
        assertThat(notifier.scheduled[message.id]).isEqualTo(date(2026, 3, 27, 9) + ScheduledMessagesEngine.NOTIFICATION_GRACE_MS)
        engine.tick()
        assertThat(sent).isEmpty()
        now = date(2026, 3, 27, 9, 0)
        engine.tick()
        assertThat(sent).containsExactly("Dobré ráno")
        val next = engine.messages.value.first().nextTimeMs(BRATISLAVA)!!
        assertThat(wall(next).toLocalDateTime()).isEqualTo(LocalDateTime.of(2026, 3, 28, 9, 0))
        assertThat(notifier.scheduled[message.id]).isEqualTo(next + ScheduledMessagesEngine.NOTIFICATION_GRACE_MS)
        now = date(2026, 3, 31, 12) // app closed for three days: one message, then the next future occurrence
        engine.tick()
        assertThat(sent).hasSize(2)
        assertThat(wall(engine.messages.value.first().nextTimeMs(BRATISLAVA)!!).dayOfMonth).isEqualTo(1)
    }

    @Test
    fun deviceModeOneOffIsRemovedAfterSending() = runTest {
        var now = date(2026, 5, 1, 10)
        val notifier = RecordingNotifier()
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), null, notifier, { BRATISLAVA }, { now }) { _, _ -> true }
        val message = engine.schedule("!r", "R", "x", date(2026, 5, 1, 11), ScheduleRepeat.NEVER, ScheduleMode.DEVICE).getOrThrow()
        now = date(2026, 5, 1, 11, 1)
        engine.tick()
        assertThat(engine.messages.value).isEmpty()
        assertThat(notifier.cancelled).containsExactly(message.id)
    }

    @Test
    fun failedSendKeepsTheMessageWithAProblem() = runTest {
        var now = date(2026, 5, 1, 10)
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), null, zone = { BRATISLAVA }, now = { now }) { _, _ -> false }
        engine.schedule("!r", "R", "x", date(2026, 5, 1, 10, 30), ScheduleRepeat.NEVER, ScheduleMode.DEVICE).getOrThrow()
        now = date(2026, 5, 1, 10, 31)
        engine.tick()
        assertThat(engine.messages.value.first().problem).isEqualTo(ScheduleProblem.SEND_FAILED)
    }

    @Test
    fun sendNowBeforeTheDateConsumesTheNextOccurrence() = runTest {
        var sent = 0
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), null, zone = { BRATISLAVA }, now = { date(2026, 5, 1, 10) }) { _, _ -> sent++; true }
        val weekly = engine.schedule("!r", "R", "x", date(2026, 5, 4, 9), ScheduleRepeat.WEEKLY, ScheduleMode.DEVICE).getOrThrow()
        assertThat(engine.sendImmediately(weekly.id)).isTrue()
        assertThat(sent).isEqualTo(1)
        assertThat(wall(engine.messages.value.first().nextTimeMs(BRATISLAVA)!!).dayOfMonth).isEqualTo(11)
    }

    @Test
    fun serverModeKeepsTenRepeatsAheadAndTopsUp() = runTest {
        val server = FakeDelayedServer()
        var now = date(2026, 1, 1, 12)
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), server, zone = { BRATISLAVA }, now = { now }) { _, _ -> error("no local send") }
        assertThat(engine.serverSupportsDelayedEvents()).isTrue()
        val message = engine.schedule("!open:psst.pro", "Oznamy", "Odpad", date(2026, 1, 2, 19), ScheduleRepeat.WEEKLY, ScheduleMode.SERVER).getOrThrow()
        assertThat(message.serverDelays).hasSize(10)
        assertThat(server.sends).hasSize(10)
        assertThat(server.sends.first().second).isEqualTo(31 * 3_600_000L)
        assertThat(server.sends.map { it.second }).isInOrder()
        now = date(2026, 1, 10, 12)
        server.waiting.removeAt(0)
        server.waiting.removeAt(0)
        engine.tick(forceServerSync = true)
        val updated = engine.messages.value.first { it.id == message.id }
        assertThat(updated.sentCount).isEqualTo(2)
        assertThat(updated.serverDelays).hasSize(10)
        assertThat(server.sends).hasSize(12)
        assertThat(updated.nextServerIndex).isEqualTo(12)
        engine.cancel(message.id)
        assertThat(server.updates.count { it.second == "cancel" }).isEqualTo(10)
        assertThat(engine.messages.value).isEmpty()
    }

    @Test
    fun serverModeOneOffIsRemovedOnceSent() = runTest {
        val server = FakeDelayedServer()
        var now = date(2026, 1, 1, 12)
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), server, zone = { BRATISLAVA }, now = { now }) { _, _ -> false }
        engine.schedule("!open", "O", "raz", date(2026, 1, 1, 13), ScheduleRepeat.NEVER, ScheduleMode.SERVER).getOrThrow()
        assertThat(server.sends).hasSize(1)
        now = date(2026, 1, 1, 13, 5)
        server.waiting.clear()
        engine.tick(forceServerSync = true)
        assertThat(engine.messages.value).isEmpty()
    }

    @Test
    fun serverModeEditCancelsAndRecreates() = runTest {
        val server = FakeDelayedServer()
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), server, zone = { BRATISLAVA }, now = { date(2026, 1, 1, 12) }) { _, _ -> false }
        val message = engine.schedule("!open", "O", "raz", date(2026, 1, 2, 13), ScheduleRepeat.NEVER, ScheduleMode.SERVER).getOrThrow()
        val edited = engine.update(message.id, "dva", date(2026, 1, 3, 13), ScheduleRepeat.NEVER).getOrThrow()
        assertThat(server.updates).containsExactly("d1" to "cancel")
        assertThat(server.sends).hasSize(2)
        assertThat(edited.id).isEqualTo(message.id)
        assertThat(edited.body).isEqualTo("dva")
        assertThat(edited.serverDelays).hasSize(1)
        assertThat(server.sends.last().first).isEqualTo("dva")
    }

    @Test
    fun serverRejectionIsReported() = runTest {
        val server = FakeDelayedServer().apply { rejectSends = true }
        val engine = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), server, zone = { BRATISLAVA }, now = { date(2026, 1, 1, 12) }) { _, _ -> false }
        val result = engine.schedule("!open", "O", "x", date(2026, 1, 2, 12), ScheduleRepeat.NEVER, ScheduleMode.SERVER)
        assertThat((result.exceptionOrNull() as ScheduleException).problem).isEqualTo(ScheduleProblem.DELAY_TOO_LONG)
        assertThat(engine.messages.value).isEmpty()
        val farAway = ScheduledMessagesEngine(account, InMemoryScheduledMessageStore(), FakeDelayedServer(), zone = { BRATISLAVA }, now = { date(2026, 1, 1, 12) }) { _, _ -> false }
        val far = farAway.schedule("!o", "O", "x", date(2027, 6, 1, 12), ScheduleRepeat.NEVER, ScheduleMode.SERVER)
        assertThat((far.exceptionOrNull() as ScheduleException).problem).isEqualTo(ScheduleProblem.DELAY_TOO_LONG)
    }

    @Test
    fun unreadableStoreIsNeverOverwritten() = runTest {
        val store = object : io.element.android.libraries.psstl2b.schedule.ScheduledMessageStore {
            var saves = 0
            override fun load(): List<ScheduledMessage>? = null
            override fun save(messages: List<ScheduledMessage>): Boolean {
                saves++
                return true
            }
        }
        val engine = ScheduledMessagesEngine(account, store, null, zone = { BRATISLAVA }) { _, _ -> true }
        assertThat(engine.schedule("!r", "R", "x", System.currentTimeMillis() + 60_000, ScheduleRepeat.NEVER, ScheduleMode.DEVICE).isFailure).isTrue()
        assertThat(store.saves).isEqualTo(0)
        assertThat(engine.isStoreUnavailable).isTrue()
    }
}
