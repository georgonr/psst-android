/*
 * PSST (R-2701, F): QA regression — a connected session ends when an admin on another device turns the walkie-talkie off.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstptt.PsstPttState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PttParentStateTest {
    private val ptt = "!ptt:psst.pro"

    @Test
    fun `off or another PTT room ends the session, on with the same room or unknown keeps it`() {
        assertThat(isPttTurnedOff(PsstPttState.fromJson("""{"enabled":false,"version":1}"""), ptt)).isTrue()
        assertThat(isPttTurnedOff(PsstPttState.fromJson("""{"enabled":true,"room_id":"!other:psst.pro","version":1}"""), ptt)).isTrue()
        assertThat(isPttTurnedOff(PsstPttState(enabled = true, roomID = null), ptt)).isTrue()
        assertThat(isPttTurnedOff(PsstPttState.fromJson("""{"enabled":true,"room_id":"!ptt:psst.pro","version":1}"""), ptt)).isFalse()
        assertThat(isPttTurnedOff(null, ptt)).isFalse()
    }

    @Test
    fun `the parent's state is re-read every 10 s while connected, failures do not stop it`() = runTest {
        var reads = 0
        val job = backgroundScope.launchParentStateRefresh {
            reads++
            if (reads == 2) error("offline")
        }
        runCurrent()
        assertThat(reads).isEqualTo(0)
        advanceTimeBy(PTT_PARENT_STATE_REFRESH_MS + 1)
        assertThat(reads).isEqualTo(1)
        advanceTimeBy(2 * PTT_PARENT_STATE_REFRESH_MS)
        assertThat(reads).isEqualTo(3)
        job.cancel()
        advanceTimeBy(5 * PTT_PARENT_STATE_REFRESH_MS)
        assertThat(reads).isEqualTo(3)
    }
}
