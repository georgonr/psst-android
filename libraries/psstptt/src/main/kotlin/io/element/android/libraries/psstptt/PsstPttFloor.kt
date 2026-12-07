/*
 * PSST (R-2701, F): floor control of the walkie-talkie — who holds the floor, whether this device may take it and who
 * wins when two takes overlap. Pure logic (the clock is passed in), the same on every platform:
 *
 *   holder    the latest take without a matching release, from a user who still has an active RTC membership
 *             (a take younger than MEMBERSHIP_GRACE_MS counts while the membership is still on its way; a take older
 *             than STALE_AFTER_MS is dropped, so a lost release never blocks the channel)
 *   press     nobody holds the floor → take (start tone, „Vysielate“); somebody does → busy tone, „Hovorí <meno>“
 *   conflict  overlapping takes → the earliest origin_server_ts wins, ties: the smaller user ID; the loser mutes,
 *             plays the busy tone and sends a release
 *   max       60 s of transmission, then an automatic release
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstptt

/** A take the floor logic knows: [serverTimestamp] = origin_server_ts, [receivedAt] = local clock when it came in. */
data class PsstPttTake(
    val userID: String,
    val seq: Int,
    val serverTimestamp: Long?,
    val receivedAt: Long,
)

enum class PsstPttLocalOutcome {
    /** This device does not transmit. */
    IDLE,

    /** This device transmits and holds the floor. */
    HOLDING,

    /** Another take overlaps, but this device's own take has no server timestamp yet. */
    UNDECIDED,

    /** Another take overlapping this device's one wins: mute, busy tone, release. */
    LOST,
}

class PsstPttFloor(
    private val ownUserID: String,
) {
    companion object {
        const val MAX_TRANSMISSION_MS = 60_000L
        const val STALE_AFTER_MS = MAX_TRANSMISSION_MS + 5_000L
        const val MEMBERSHIP_GRACE_MS = 10_000L

        /** The winner of overlapping takes: earliest server timestamp, ties: the smaller user ID. */
        val ORDER: Comparator<PsstPttTake> = compareBy<PsstPttTake> { it.serverTimestamp ?: Long.MAX_VALUE }.thenBy { it.userID }
    }

    /** The latest unreleased take per user, from other users and from this user's other devices. */
    private val takes = LinkedHashMap<String, PsstPttTake>()

    /** The highest released seq per user (a release can arrive before its take). */
    private val released = HashMap<String, Int>()

    /** This device's own take while transmitting. */
    var localTake: PsstPttTake? = null
        private set

    private var lastSeq = 0

    /** The seqs this device sent: their echoes are not somebody else's take. */
    private val ownSeqs = HashSet<Int>()

    /** A new seq for this device's next take: increasing, also across restarts (seconds since the epoch). */
    fun nextSeq(now: Long): Int {
        val candidate = (now / 1000).toInt()
        lastSeq = if (candidate > lastSeq) candidate else lastSeq + 1
        return lastSeq
    }

    /**
     * A floor event from the timeline (also this device's own echo). Returns true when the known takes changed.
     */
    fun onEvent(sender: String, event: PsstPttFloorEvent, serverTimestamp: Long, now: Long): Boolean {
        val local = localTake
        if (sender == ownUserID && event.seq in ownSeqs) {
            // The echo of this device's own event: learn the server timestamp of the take.
            if (local != null && event.seq == local.seq && event.action == PsstPttFloorAction.TAKE && local.serverTimestamp == null) {
                localTake = local.copy(serverTimestamp = serverTimestamp)
                return true
            }
            return false
        }
        return when (event.action) {
            PsstPttFloorAction.TAKE -> {
                if ((released[sender] ?: Int.MIN_VALUE) >= event.seq) return false
                val current = takes[sender]
                if (current != null && current.seq > event.seq) return false
                takes[sender] = PsstPttTake(sender, event.seq, serverTimestamp, now)
                true
            }
            PsstPttFloorAction.RELEASE -> {
                released[sender] = maxOf(released[sender] ?: Int.MIN_VALUE, event.seq)
                val current = takes[sender]
                if (current != null && current.seq <= event.seq) {
                    takes.remove(sender)
                    true
                } else {
                    false
                }
            }
        }
    }

    /** Somebody (or this user's other device) left the session: their take is gone. */
    fun dropUser(userID: String): Boolean = takes.remove(userID) != null

    /** The takes that still count: not stale, from an active RTC member ([activeMembers] null = not known). */
    private fun activeTakes(activeMembers: Set<String>?, now: Long): List<PsstPttTake> =
        takes.values.filter { take ->
            val age = now - take.receivedAt
            age <= STALE_AFTER_MS && (activeMembers == null || take.userID in activeMembers || age <= MEMBERSHIP_GRACE_MS)
        }

    /** Who holds the floor apart from this device (null = free). */
    fun remoteHolder(activeMembers: Set<String>?, now: Long): PsstPttTake? = activeTakes(activeMembers, now).minWithOrNull(ORDER)

    /** Whether a press may take the floor now. */
    fun canTake(activeMembers: Set<String>?, now: Long): Boolean = remoteHolder(activeMembers, now) == null

    /** This device took the floor (the take is being sent). */
    fun startLocal(seq: Int, now: Long): PsstPttTake {
        val take = PsstPttTake(ownUserID, seq, null, now)
        ownSeqs += seq
        localTake = take
        return take
    }

    /** This device released the floor (button up, maximum reached, lost a conflict, disconnected). */
    fun stopLocal(): PsstPttTake? {
        val take = localTake
        localTake = null
        return take
    }

    /** Whether this device keeps the floor while it transmits. */
    fun localOutcome(activeMembers: Set<String>?, now: Long): PsstPttLocalOutcome {
        val local = localTake ?: return PsstPttLocalOutcome.IDLE
        val others = activeTakes(activeMembers, now)
        if (others.isEmpty()) return PsstPttLocalOutcome.HOLDING
        if (local.serverTimestamp == null) return PsstPttLocalOutcome.UNDECIDED
        val winner = (others + local).minWithOrNull(ORDER)
        return if (winner === local) PsstPttLocalOutcome.HOLDING else PsstPttLocalOutcome.LOST
    }

    /** Whether this device's transmission reached the maximum length. */
    fun isLocalOverMaximum(now: Long): Boolean = localTake?.let { now - it.receivedAt >= MAX_TRANSMISSION_MS } ?: false

    fun reset() {
        takes.clear()
        released.clear()
        ownSeqs.clear()
        localTake = null
    }
}
