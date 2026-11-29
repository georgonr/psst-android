/*
 * PSST (R-2612, L2-09): sends scheduled messages and keeps the server side (MSC4140) in sync — port of iOS
 * PsstTools/Schedule/ScheduledMessagesEngine.swift + ScheduledMessageStore.swift.
 *
 * Device mode (encrypted rooms): when a message is due and psst runs (foreground timer, or WorkManager on Android), the
 * text goes out through the normal send path — end-to-end encrypted like any message. A notification without the text
 * ("a scheduled message is waiting — open psst") is shown only when sending did not happen in time.
 * Server mode (unencrypted rooms): each occurrence becomes one delayed event on the server; repeating messages keep
 * [DelayedEventsApi.REPEATS_AHEAD] future occurrences scheduled and are topped up whenever the app runs.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.schedule

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/** The persisted list of scheduled messages (in encrypted rooms the text exists only here). */
interface ScheduledMessageStore {
    /** null = the file exists but could not be read: nothing is written then. */
    fun load(): List<ScheduledMessage>?
    fun save(messages: List<ScheduledMessage>): Boolean
}

class InMemoryScheduledMessageStore(var messages: List<ScheduledMessage> = emptyList()) : ScheduledMessageStore {
    override fun load() = messages
    override fun save(messages: List<ScheduledMessage>): Boolean {
        this.messages = messages
        return true
    }
}

interface ScheduleNotifier {
    /** Plans the "scheduled message is waiting" notification for [atMs] (replaces an earlier one for [id]). */
    fun schedule(id: String, atMs: Long)
    fun cancel(id: String)
}

object NoScheduleNotifier : ScheduleNotifier {
    override fun schedule(id: String, atMs: Long) = Unit
    override fun cancel(id: String) = Unit
}

sealed interface DelayedEventsResult<out T> {
    data class Success<T>(val value: T) : DelayedEventsResult<T>
    data class ServerError(val body: MatrixErrorBody) : DelayedEventsResult<Nothing>
    data object Failure : DelayedEventsResult<Nothing>
}

/** The MSC4140 endpoints (HTTP in the app, a fake in tests). */
interface DelayedEventsClient {
    suspend fun isSupported(): Boolean
    suspend fun send(roomId: String, body: String, delayMs: Long): DelayedEventsResult<String>
    suspend fun list(): DelayedEventsResult<List<DelayedEventInfo>>
    suspend fun update(delayId: String, action: String): DelayedEventsResult<Unit>
}

class ScheduledMessagesEngine(
    val accountId: String,
    private val store: ScheduledMessageStore,
    private val delayedEvents: DelayedEventsClient?,
    private val notifier: ScheduleNotifier = NoScheduleNotifier,
    val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val now: () -> Long = System::currentTimeMillis,
    /** Sends [body] into the room now through the normal (end-to-end encrypted) path. */
    private val sendNow: suspend (roomId: String, body: String) -> Boolean,
) {
    private val messagesFlow = MutableStateFlow<List<ScheduledMessage>>(emptyList())
    val messages: StateFlow<List<ScheduledMessage>> = messagesFlow.asStateFlow()
    private val mutex = Mutex()
    private var lastServerSync: Long? = null
    private var serverSupport: Boolean? = null
    var isStoreUnavailable = false
        private set

    init {
        refreshList()
    }

    // MARK: - Store helpers

    private fun all(): List<ScheduledMessage> {
        val loaded = store.load()
        isStoreUnavailable = loaded == null
        return loaded.orEmpty()
    }

    private fun upsert(message: ScheduledMessage): Boolean {
        if (isStoreUnavailable) return false
        val list = all()
        if (isStoreUnavailable) return false
        val updated = if (list.any { it.id == message.id }) list.map { if (it.id == message.id) message else it } else list + message
        return store.save(updated)
    }

    private fun remove(id: String) {
        val list = all()
        if (!isStoreUnavailable) store.save(list.filterNot { it.id == id })
    }

    private fun find(id: String) = all().firstOrNull { it.id == id }

    fun refreshList() {
        val z = zone()
        messagesFlow.value = all().filter { it.accountId == accountId }.sortedBy { it.nextTimeMs(z) ?: Long.MAX_VALUE }
    }

    fun messages(roomId: String) = messages.value.filter { it.roomId == roomId }

    suspend fun serverSupportsDelayedEvents(): Boolean {
        serverSupport?.let { return it }
        val client = delayedEvents ?: return false
        return client.isSupported().also { serverSupport = it }
    }

    // MARK: - Scheduling

    suspend fun schedule(roomId: String, roomName: String, body: String, timeMs: Long, repeat: ScheduleRepeat, mode: ScheduleMode): Result<ScheduledMessage> =
        mutex.withLock {
            activate(ScheduledMessage(accountId = accountId, roomId = roomId, roomName = roomName, body = body, anchorMs = timeMs, repeat = repeat, mode = mode, createdAtMs = now()))
        }

    /** Changes text, date and repeat. Server mode: the waiting delayed events are cancelled and created again. */
    suspend fun update(id: String, body: String, timeMs: Long, repeat: ScheduleRepeat): Result<ScheduledMessage> = mutex.withLock {
        val message = find(id) ?: return@withLock Result.failure(ScheduleException(ScheduleProblem.SEND_FAILED))
        if (message.mode == ScheduleMode.SERVER) cancelServerDelays(message)
        activate(message.copy(body = body, anchorMs = timeMs, repeat = repeat, nextIndex = 0, serverDelays = emptyList(), nextServerIndex = 0, problem = null))
    }

    suspend fun cancel(id: String) = mutex.withLock {
        val message = find(id) ?: return@withLock
        if (message.mode == ScheduleMode.SERVER) cancelServerDelays(message)
        notifier.cancel(id)
        remove(id)
        refreshList()
    }

    /** "Send now": device mode sends the next occurrence immediately; server mode asks the server to send now. */
    suspend fun sendImmediately(id: String): Boolean = mutex.withLock {
        val message = find(id) ?: return@withLock false
        when (message.mode) {
            ScheduleMode.DEVICE -> sendDevice(message, now()).also { refreshList() }
            ScheduleMode.SERVER -> {
                val client = delayedEvents ?: return@withLock false
                val first = message.serverDelays.minByOrNull { it.timeMs } ?: return@withLock false
                if (client.update(first.delayId, "send") !is DelayedEventsResult.Success) return@withLock false
                finishServer(
                    message.copy(
                        serverDelays = message.serverDelays.filterNot { it.delayId == first.delayId },
                        sentCount = message.sentCount + 1,
                        lastSentAtMs = now(),
                    )
                )
                refreshList()
                true
            }
        }
    }

    // MARK: - Running

    /** Sends what is due (device mode) and, at most every few minutes or when forced, syncs the server side. */
    suspend fun tick(forceServerSync: Boolean = false) = mutex.withLock {
        val current = now()
        val z = zone()
        val due = all().filter { it.accountId == accountId && it.mode == ScheduleMode.DEVICE && (it.nextTimeMs(z)?.let { t -> t <= current } ?: false) }
        for (message in due) sendDevice(message, current)
        if (forceServerSync || lastServerSync?.let { current - it >= SERVER_SYNC_INTERVAL_MS } != false) syncServer()
        refreshList()
    }

    /** The earliest device-mode due time of this account (for the WorkManager wake-up). */
    fun nextDeviceDueMs(): Long? {
        val z = zone()
        return all().filter { it.accountId == accountId && it.mode == ScheduleMode.DEVICE }.mapNotNull { it.nextTimeMs(z) }.minOrNull()
    }

    private suspend fun syncServer() {
        val serverMessages = all().filter { it.accountId == accountId && it.mode == ScheduleMode.SERVER }
        val client = delayedEvents ?: return
        if (serverMessages.isEmpty()) return
        val list = client.list() as? DelayedEventsResult.Success ?: return
        lastServerSync = now()
        val waiting = list.value.map { it.delayId }.toSet()
        val current = now()
        for (message in serverMessages) {
            val gone = message.serverDelays.filterNot { it.delayId in waiting }
            var updated = message.copy(serverDelays = message.serverDelays.filter { it.delayId in waiting })
            // A delayed event that disappeared after its date was sent by the server; earlier = cancelled elsewhere.
            for (delay in gone) {
                if (delay.timeMs <= current + 60_000) {
                    updated = updated.copy(sentCount = updated.sentCount + 1, lastSentAtMs = maxOf(updated.lastSentAtMs ?: 0, delay.timeMs))
                }
            }
            finishServer(updated)
        }
    }

    private suspend fun activate(message: ScheduledMessage): Result<ScheduledMessage> {
        when (message.mode) {
            ScheduleMode.DEVICE -> {
                if (!upsert(message)) return Result.failure(ScheduleException(ScheduleProblem.SEND_FAILED))
                message.nextTimeMs(zone())?.let { notifier.schedule(message.id, it + NOTIFICATION_GRACE_MS) }
                refreshList()
                return Result.success(message)
            }
            ScheduleMode.SERVER -> {
                val (topped, problem) = topUp(message)
                if (problem != null && topped.serverDelays.isEmpty()) return Result.failure(ScheduleException(problem))
                val stored = topped.copy(problem = problem)
                upsert(stored)
                refreshList()
                return Result.success(stored)
            }
        }
    }

    /** Creates delayed events until the message has enough waiting occurrences. Returns a problem if one failed. */
    private suspend fun topUp(message: ScheduledMessage): Pair<ScheduledMessage, ScheduleProblem?> {
        val client = delayedEvents ?: return message to ScheduleProblem.SERVER_REJECTED
        val current = now()
        val z = zone()
        val wanted = (if (message.repeat == ScheduleRepeat.NEVER) 1 else DelayedEventsApi.REPEATS_AHEAD) - message.serverDelays.size
        if (wanted <= 0) return message to null
        val limit = current + DelayedEventsApi.MAXIMUM_DELAY_MS
        // Skip occurrences that are already (almost) due — the server needs a positive delay.
        var fromIndex = message.nextServerIndex
        while (true) {
            val date = ScheduleMath.occurrence(fromIndex, message.anchorMs, message.repeat, z) ?: break
            if (date > current + 5_000 || message.repeat == ScheduleRepeat.NEVER) break
            fromIndex++
        }
        val occurrences = ScheduleMath.occurrences(fromIndex, wanted, limit, message.anchorMs, message.repeat, z)
        var result = message
        for (occurrence in occurrences) {
            val delay = maxOf(1_000, occurrence.timeMs - current)
            when (val sent = client.send(message.roomId, message.body, delay)) {
                is DelayedEventsResult.Success -> result = result.copy(
                    serverDelays = result.serverDelays + ServerDelay(sent.value, occurrence.index, occurrence.timeMs),
                    nextServerIndex = occurrence.index + 1,
                )
                is DelayedEventsResult.ServerError ->
                    return result to if (sent.body.errcode?.contains("MAX_DELAY") == true) ScheduleProblem.DELAY_TOO_LONG else ScheduleProblem.SERVER_REJECTED
                DelayedEventsResult.Failure -> return result to ScheduleProblem.SERVER_REJECTED
            }
        }
        if (occurrences.isEmpty() && result.serverDelays.isEmpty() && result.nextServerIndex == 0) {
            return result to ScheduleProblem.DELAY_TOO_LONG // the first date lies beyond the longest delay the server accepts
        }
        return result to null
    }

    private suspend fun finishServer(message: ScheduledMessage) {
        var updated = message
        if (updated.repeat != ScheduleRepeat.NEVER) {
            val (topped, problem) = topUp(updated)
            updated = topped.copy(problem = problem)
        }
        if (updated.serverDelays.isEmpty() && updated.problem == null) remove(updated.id) else upsert(updated)
    }

    private suspend fun cancelServerDelays(message: ScheduledMessage) {
        val client = delayedEvents ?: return
        for (delay in message.serverDelays) client.update(delay.delayId, "cancel")
    }

    private suspend fun sendDevice(message: ScheduledMessage, atMs: Long): Boolean {
        if (!sendNow(message.roomId, message.body)) {
            upsert(message.copy(problem = ScheduleProblem.SEND_FAILED))
            return false
        }
        val z = zone()
        // Missed occurrences (app not running) are not sent in a burst: continue with the next future one.
        val following = ScheduleMath.next(atMs, message.anchorMs, message.repeat, z)?.index ?: 0
        val nextIndex = maxOf(message.nextIndex + 1, following)
        val sent = message.copy(sentCount = message.sentCount + 1, lastSentAtMs = atMs, problem = null)
        val nextDate = ScheduleMath.occurrence(nextIndex, message.anchorMs, message.repeat, z)
        if (nextDate != null) {
            upsert(sent.copy(nextIndex = nextIndex))
            notifier.schedule(message.id, nextDate + NOTIFICATION_GRACE_MS)
        } else {
            notifier.cancel(message.id)
            remove(message.id)
        }
        return true
    }

    companion object {
        /** The notification shows this long after the due date if the message still wasn't sent. */
        const val NOTIFICATION_GRACE_MS = 120_000L
        const val FOREGROUND_INTERVAL_MS = 20_000L
        const val SERVER_SYNC_INTERVAL_MS = 300_000L
    }
}

class ScheduleException(val problem: ScheduleProblem) : Exception(problem.raw)
