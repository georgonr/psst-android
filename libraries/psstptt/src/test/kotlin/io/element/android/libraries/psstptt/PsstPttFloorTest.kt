/*
 * PSST (R-2701, F): floor control — holder, busy, conflicts, stale takes, the 60 s maximum.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstptt

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PsstPttFloorTest {
    private val me = "@me:psst.pro"
    private val alice = "@alice:psst.pro"
    private val bob = "@bob:psst.pro"
    private val members = setOf(me, alice, bob)

    @Test
    fun `a free floor can be taken, a held one is busy until released`() {
        val floor = PsstPttFloor(me)
        assertThat(floor.canTake(members, 0)).isTrue()
        floor.onEvent(alice, PsstPttFloorEvent.take(5), serverTimestamp = 1_000, now = 1_000)
        assertThat(floor.canTake(members, 1_500)).isFalse()
        assertThat(floor.remoteHolder(members, 1_500)!!.userID).isEqualTo(alice)
        // A release of an older seq does not free it
        floor.onEvent(alice, PsstPttFloorEvent.release(4), serverTimestamp = 1_600, now = 1_600)
        assertThat(floor.remoteHolder(members, 1_700)!!.userID).isEqualTo(alice)
        floor.onEvent(alice, PsstPttFloorEvent.release(5), serverTimestamp = 2_000, now = 2_000)
        assertThat(floor.canTake(members, 2_100)).isTrue()
    }

    @Test
    fun `a release that arrives before its take wins`() {
        val floor = PsstPttFloor(me)
        floor.onEvent(alice, PsstPttFloorEvent.release(5), serverTimestamp = 2_000, now = 2_000)
        assertThat(floor.onEvent(alice, PsstPttFloorEvent.take(5), serverTimestamp = 1_000, now = 2_010)).isFalse()
        assertThat(floor.remoteHolder(members, 2_100)).isNull()
        // The next take counts again
        floor.onEvent(alice, PsstPttFloorEvent.take(6), serverTimestamp = 3_000, now = 3_000)
        assertThat(floor.remoteHolder(members, 3_100)!!.seq).isEqualTo(6)
    }

    @Test
    fun `the holder must have an active RTC membership`() {
        val floor = PsstPttFloor(me)
        floor.onEvent(alice, PsstPttFloorEvent.take(5), serverTimestamp = 0, now = 0)
        // Membership not seen yet: the take counts during the grace time, then not
        assertThat(floor.remoteHolder(setOf(me), 5_000)).isNotNull()
        assertThat(floor.remoteHolder(setOf(me), PsstPttFloor.MEMBERSHIP_GRACE_MS + 1)).isNull()
        assertThat(floor.remoteHolder(members, PsstPttFloor.MEMBERSHIP_GRACE_MS + 1)).isNotNull()
        // Unknown membership list: not filtered
        assertThat(floor.remoteHolder(null, PsstPttFloor.MEMBERSHIP_GRACE_MS + 1)).isNotNull()
        assertThat(floor.dropUser(alice)).isTrue()
        assertThat(floor.remoteHolder(members, 20_000)).isNull()
    }

    @Test
    fun `a lost release does not block the channel for ever`() {
        val floor = PsstPttFloor(me)
        floor.onEvent(alice, PsstPttFloorEvent.take(5), serverTimestamp = 0, now = 0)
        assertThat(floor.remoteHolder(members, PsstPttFloor.MAX_TRANSMISSION_MS)).isNotNull()
        assertThat(floor.remoteHolder(members, PsstPttFloor.STALE_AFTER_MS + 1)).isNull()
    }

    @Test
    fun `the latest take of a user replaces the older one`() {
        val floor = PsstPttFloor(me)
        floor.onEvent(alice, PsstPttFloorEvent.take(5), serverTimestamp = 0, now = 0)
        floor.onEvent(alice, PsstPttFloorEvent.take(6), serverTimestamp = 100, now = 100)
        assertThat(floor.onEvent(alice, PsstPttFloorEvent.take(4), serverTimestamp = 50, now = 150)).isFalse()
        assertThat(floor.remoteHolder(members, 200)!!.seq).isEqualTo(6)
        floor.onEvent(alice, PsstPttFloorEvent.release(6), serverTimestamp = 300, now = 300)
        assertThat(floor.remoteHolder(members, 400)).isNull()
    }

    @Test
    fun `own echo gives the take its server timestamp and is not a remote take`() {
        val floor = PsstPttFloor(me)
        val seq = floor.nextSeq(10_000)
        floor.startLocal(seq, now = 10_000)
        assertThat(floor.localOutcome(members, 10_010)).isEqualTo(PsstPttLocalOutcome.HOLDING)
        floor.onEvent(me, PsstPttFloorEvent.take(seq), serverTimestamp = 10_050, now = 10_100)
        assertThat(floor.localTake!!.serverTimestamp).isEqualTo(10_050)
        assertThat(floor.remoteHolder(members, 10_200)).isNull()
        floor.stopLocal()
        // Late echoes of this device's own take and release are ignored
        floor.onEvent(me, PsstPttFloorEvent.take(seq), serverTimestamp = 10_050, now = 10_300)
        floor.onEvent(me, PsstPttFloorEvent.release(seq), serverTimestamp = 10_400, now = 10_400)
        assertThat(floor.remoteHolder(members, 10_500)).isNull()
        assertThat(floor.localOutcome(members, 10_500)).isEqualTo(PsstPttLocalOutcome.IDLE)
    }

    @Test
    fun `my other device holding the floor is a remote holder`() {
        val floor = PsstPttFloor(me)
        floor.onEvent(me, PsstPttFloorEvent.take(42), serverTimestamp = 0, now = 0)
        assertThat(floor.remoteHolder(members, 10)!!.userID).isEqualTo(me)
        assertThat(floor.canTake(members, 10)).isFalse()
    }

    @Test
    fun `conflict - the earliest take wins`() {
        val floor = PsstPttFloor(me)
        val seq = floor.nextSeq(1_000)
        floor.startLocal(seq, now = 1_000)
        // Alice's take arrives before my echo: undecided
        floor.onEvent(alice, PsstPttFloorEvent.take(9), serverTimestamp = 1_020, now = 1_100)
        assertThat(floor.localOutcome(members, 1_100)).isEqualTo(PsstPttLocalOutcome.UNDECIDED)
        // My take reached the server first: I keep the floor
        floor.onEvent(me, PsstPttFloorEvent.take(seq), serverTimestamp = 1_010, now = 1_150)
        assertThat(floor.localOutcome(members, 1_150)).isEqualTo(PsstPttLocalOutcome.HOLDING)
    }

    @Test
    fun `conflict - the later take loses`() {
        val floor = PsstPttFloor(me)
        val seq = floor.nextSeq(1_000)
        floor.startLocal(seq, now = 1_000)
        floor.onEvent(me, PsstPttFloorEvent.take(seq), serverTimestamp = 1_030, now = 1_050)
        floor.onEvent(bob, PsstPttFloorEvent.take(3), serverTimestamp = 1_020, now = 1_100)
        assertThat(floor.localOutcome(members, 1_100)).isEqualTo(PsstPttLocalOutcome.LOST)
        floor.stopLocal()
        assertThat(floor.remoteHolder(members, 1_200)!!.userID).isEqualTo(bob)
    }

    @Test
    fun `conflict - equal timestamps, the smaller user ID wins`() {
        val floor = PsstPttFloor(bob)
        val seq = floor.nextSeq(1_000)
        floor.startLocal(seq, now = 1_000)
        floor.onEvent(bob, PsstPttFloorEvent.take(seq), serverTimestamp = 1_000, now = 1_050)
        floor.onEvent(alice, PsstPttFloorEvent.take(3), serverTimestamp = 1_000, now = 1_060)
        assertThat(floor.localOutcome(members, 1_100)).isEqualTo(PsstPttLocalOutcome.LOST)

        val aliceFloor = PsstPttFloor(alice)
        val aliceSeq = aliceFloor.nextSeq(1_000)
        aliceFloor.startLocal(aliceSeq, now = 1_000)
        aliceFloor.onEvent(alice, PsstPttFloorEvent.take(aliceSeq), serverTimestamp = 1_000, now = 1_050)
        aliceFloor.onEvent(bob, PsstPttFloorEvent.take(seq), serverTimestamp = 1_000, now = 1_060)
        assertThat(aliceFloor.localOutcome(members, 1_100)).isEqualTo(PsstPttLocalOutcome.HOLDING)
    }

    @Test
    fun `sixty seconds maximum`() {
        val floor = PsstPttFloor(me)
        floor.startLocal(floor.nextSeq(0), now = 0)
        assertThat(floor.isLocalOverMaximum(59_999)).isFalse()
        assertThat(floor.isLocalOverMaximum(60_000)).isTrue()
        floor.stopLocal()
        assertThat(floor.isLocalOverMaximum(70_000)).isFalse()
    }

    @Test
    fun `seq increases`() {
        val floor = PsstPttFloor(me)
        val first = floor.nextSeq(1_700_000_000_000)
        assertThat(first).isEqualTo(1_700_000_000)
        assertThat(floor.nextSeq(1_700_000_000_000)).isEqualTo(first + 1)
        assertThat(floor.nextSeq(1_600_000_000_000)).isEqualTo(first + 2)
    }
}
