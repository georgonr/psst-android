/*
 * PSST (R-2701-UX, A0.5): who speaks in a walkie-talkie this device is not connected to.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.community.PsstRawEvent
import io.element.android.libraries.matrix.test.room.psst.community.FakePsstCommunityMatrixService
import io.element.android.libraries.psstptt.PsstPttEventType
import io.element.android.libraries.psstptt.PsstPttFloorEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PttFloorMonitorTest {
    private val ptt = RoomId("!ptt:psst.pro")

    private fun floor(sender: String, event: PsstPttFloorEvent, ts: Long) =
        ptt to (PsstPttEventType.FLOOR to PsstRawEvent("\$e$ts", PsstPttEventType.FLOOR, sender, null, ts, event.json))

    @Test
    fun `a take shows the speaker until the release`() = runTest {
        val raw = FakePsstCommunityMatrixService()
        var now = 1_000L
        val monitor = PttFloorMonitor(raw, "@me:psst.pro", backgroundScope, clock = { now })
        monitor.holder(ptt, setOf("@ana:psst.pro")).test {
            assertThat(awaitItem()).isNull()
            runCurrent() // the live-event subscription starts
            raw.live.emit(floor("@ana:psst.pro", PsstPttFloorEvent.take(5), now))
            runCurrent()
            assertThat(awaitItem()).isEqualTo("@ana:psst.pro")
            now += 2_000
            raw.live.emit(floor("@ana:psst.pro", PsstPttFloorEvent.release(5), now))
            runCurrent()
            assertThat(awaitItem()).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a take from somebody without an RTC membership expires after the grace period`() = runTest {
        val raw = FakePsstCommunityMatrixService()
        var now = 1_000L
        val monitor = PttFloorMonitor(raw, "@me:psst.pro", backgroundScope, clock = { now })
        monitor.holder(ptt, emptySet()).test {
            assertThat(awaitItem()).isNull()
            runCurrent() // the live-event subscription starts
            raw.live.emit(floor("@ben:psst.pro", PsstPttFloorEvent.take(9), now))
            runCurrent()
            assertThat(awaitItem()).isEqualTo("@ben:psst.pro")
            now += 11_000
            advanceTimeBy(1_100)
            assertThat(awaitItem()).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }
}
