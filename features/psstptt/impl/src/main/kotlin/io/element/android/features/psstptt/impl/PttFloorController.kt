/*
 * PSST (R-2701, F): floor control of a connected walkie-talkie — the press / release of the talk button, the
 * eu.macet.psst.ptt_floor events, the microphone (muted unless this device holds the floor), the tones and what the
 * bar and the notification show. The rules are PsstPttFloor's (libraries/psstptt).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import io.element.android.features.psstptt.api.PsstPttSessionState.Floor
import io.element.android.features.psstptt.api.PsstPttSessionState.SendFailure
import io.element.android.libraries.matrix.api.room.psst.community.PsstUnsignedDeviceException
import io.element.android.libraries.psstptt.PsstPttFloor
import io.element.android.libraries.psstptt.PsstPttFloorAction
import io.element.android.libraries.psstptt.PsstPttFloorEvent
import io.element.android.libraries.psstptt.PsstPttLocalOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** A floor event of the PTT room's timeline (decrypted), with its origin_server_ts. */
data class PttFloorIncoming(val sender: String, val event: PsstPttFloorEvent, val serverTimestamp: Long)

/** The Matrix side of the floor. */
interface PttFloorTransport {
    /** Sends the event to the PTT room (encrypted). */
    suspend fun send(event: PsstPttFloorEvent): Result<Unit>

    /** The floor events the sync brings (also this device's own echoes). */
    val events: Flow<PttFloorIncoming>

    /** The users with an active MatrixRTC membership in the PTT room. */
    val activeMembers: Flow<Set<String>>

    /** „Hovorí <meno>“: my custom name or the display name. */
    suspend fun displayName(userId: String): String

    /** `POST /_psst/ptt/wake` after a take: fire and forget. */
    fun wake()
}

/** The microphone of the session: muted unless this device transmits. */
fun interface PttMicrophone {
    fun setEnabled(enabled: Boolean)
}

interface PttTones {
    fun start()
    fun end()
    fun busy()
}

class PttFloorController(
    private val ownUserId: String,
    private val transport: PttFloorTransport,
    private val microphone: PttMicrophone,
    private val tones: PttTones,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    private val floor = PsstPttFloor(ownUserId)
    private val _state = MutableStateFlow<Floor>(Floor.Idle)
    val state: StateFlow<Floor> = _state

    /** PSST (R-2701-UX QA, Q4): a take that could not be sent is never silent — the screens show why. */
    private val _sendFailure = MutableStateFlow<SendFailure?>(null)
    val sendFailure: StateFlow<SendFailure?> = _sendFailure

    private var members: Set<String>? = null
    private val names = HashMap<String, String>()
    private var remoteHolderId: String? = null
    private var isBusyPressed = false
    private var jobs = emptyList<Job>()
    private var senderJob: Job? = null

    /** Floor events go out one after the other, in order (a release never overtakes its take). */
    private val outgoing = Channel<PsstPttFloorEvent>(Channel.UNLIMITED)

    fun start() {
        jobs = listOf(
            scope.launch { transport.events.collect(::onIncoming) },
            scope.launch {
                transport.activeMembers.collect {
                    members = it
                    update()
                }
            },
        )
        senderJob = scope.launch {
            for (event in outgoing) {
                val result = transport.send(event)
                if (result.isSuccess && event.action == PsstPttFloorAction.TAKE) transport.wake()
                if (result.isFailure && event.action == PsstPttFloorAction.TAKE) {
                    Timber.w(result.exceptionOrNull(), "PSST: take not sent, stop transmitting")
                    _sendFailure.value = result.exceptionOrNull().toSendFailure()
                    isBusyPressed = false
                    if (floor.localTake?.seq == event.seq) {
                        stopTransmitting(sendRelease = false, tone = { tones.end() })
                    } else {
                        update()
                    }
                }
            }
        }
        jobs = jobs + listOf(
            // Seconds left, the 60 s maximum, stale holders.
            scope.launch {
                while (isActive) {
                    delay(TICK_MS)
                    if (floor.isLocalOverMaximum(clock())) {
                        release()
                    } else {
                        update()
                    }
                }
            },
        )
    }

    /** Talk button down. */
    fun press() {
        if (floor.localTake != null) return
        _sendFailure.value = null
        val now = clock()
        if (!floor.canTake(members, now)) {
            isBusyPressed = true
            tones.busy()
            update()
            return
        }
        val seq = floor.nextSeq(now)
        floor.startLocal(seq, now)
        microphone.setEnabled(true)
        tones.start()
        outgoing.trySend(PsstPttFloorEvent.take(seq))
        update()
    }

    /** Talk button up. */
    fun release() {
        isBusyPressed = false
        if (floor.localTake != null) {
            stopTransmitting(sendRelease = true, tone = { tones.end() })
        } else {
            update()
        }
    }

    fun dismissSendFailure() {
        _sendFailure.value = null
    }

    fun toggle() = if (floor.localTake != null) release() else press()

    /** Disconnecting: release when transmitting (the release still goes out, for at most [flushTimeoutMs]), stop listening. */
    suspend fun stop(flushTimeoutMs: Long = 2_000) {
        if (floor.localTake != null) stopTransmitting(sendRelease = true, tone = {})
        outgoing.close()
        jobs.forEach { it.cancel() }
        if (withTimeoutOrNull(flushTimeoutMs) { senderJob?.join() } == null) senderJob?.cancel()
    }

    private fun stopTransmitting(sendRelease: Boolean, tone: () -> Unit, lost: Boolean = false) {
        val take = floor.stopLocal() ?: return
        microphone.setEnabled(false)
        tone()
        if (sendRelease) outgoing.trySend(PsstPttFloorEvent.release(take.seq))
        // After a lost conflict the busy tone was played: the winner's start needs no second tone.
        if (lost) remoteHolderId = floor.remoteHolder(members, clock())?.userID
        update()
    }

    private fun onIncoming(incoming: PttFloorIncoming) {
        if (floor.onEvent(incoming.sender, incoming.event, incoming.serverTimestamp, clock())) {
            if (floor.localOutcome(members, clock()) == PsstPttLocalOutcome.LOST) {
                // Two takes overlapped and the other one was earlier: mute at once, busy tone, release.
                stopTransmitting(sendRelease = true, tone = { tones.busy() }, lost = true)
            } else {
                update()
            }
        }
    }

    private fun update() {
        val now = clock()
        if (floor.localOutcome(members, now) == PsstPttLocalOutcome.LOST) {
            stopTransmitting(sendRelease = true, tone = { tones.busy() }, lost = true)
            return
        }
        val local = floor.localTake
        val holder = floor.remoteHolder(members, now)?.userID
        if (local == null && holder != remoteHolderId) {
            // Receivers play the start / end tones too.
            when {
                holder != null -> tones.start()
                remoteHolderId != null -> tones.end()
            }
        }
        if (local == null) remoteHolderId = holder
        _state.value = when {
            local != null -> Floor.Transmitting(secondsLeft(now - local.receivedAt))
            holder != null && isBusyPressed -> Floor.Busy(nameOf(holder), holder)
            holder != null -> Floor.Receiving(nameOf(holder), holder)
            else -> Floor.Idle
        }
    }

    private fun secondsLeft(elapsedMs: Long): Int = ((PsstPttFloor.MAX_TRANSMISSION_MS - elapsedMs + 999) / 1000).toInt().coerceIn(0, 60)

    private fun nameOf(userId: String): String {
        names[userId]?.let { return it }
        val fallback = userId.removePrefix("@").substringBefore(':')
        names[userId] = fallback
        scope.launch {
            val name = runCatching { transport.displayName(userId) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@launch
            names[userId] = name
            update()
        }
        return fallback
    }

    private companion object {
        const val TICK_MS = 1_000L
    }
}

internal fun Throwable?.toSendFailure(): SendFailure = when {
    this is PsstUnsignedDeviceException && isOwnAccount -> SendFailure.OWN_UNSIGNED_DEVICE
    this is PsstUnsignedDeviceException -> SendFailure.MEMBER_UNSIGNED_DEVICE
    else -> SendFailure.OTHER
}
