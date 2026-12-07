/*
 * PSST (R-2701, F): floor control of a connected walkie-talkie — events sent, microphone, tones, what is shown.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstptt.api.PsstPttSessionState.Floor
import io.element.android.features.psstptt.api.PsstPttSessionState.SendFailure
import io.element.android.libraries.matrix.api.room.psst.community.PsstUnsignedDeviceException
import io.element.android.libraries.psstptt.PsstPttFloorAction
import io.element.android.libraries.psstptt.PsstPttFloorEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PttFloorControllerTest {
    private val me = "@me:psst.pro"
    private val alice = "@alice:psst.pro"

    private class FakeTransport : PttFloorTransport {
        val sent = mutableListOf<PsstPttFloorEvent>()
        var wakes = 0
        var failSends = false
        var failure: Throwable = IllegalStateException("offline")
        override suspend fun send(event: PsstPttFloorEvent): Result<Unit> {
            if (failSends) return Result.failure(failure)
            sent += event
            return Result.success(Unit)
        }
        override val events = MutableSharedFlow<PttFloorIncoming>(extraBufferCapacity = 16)
        override val activeMembers = MutableStateFlow(setOf("@me:psst.pro", "@alice:psst.pro"))
        override suspend fun displayName(userId: String) = if (userId == "@alice:psst.pro") "Alica" else userId
        override fun wake() {
            wakes++
        }
    }

    private class FakeTones : PttTones {
        val played = mutableListOf<String>()
        override fun start() {
            played += "start"
        }
        override fun end() {
            played += "end"
        }
        override fun busy() {
            played += "busy"
        }
    }

    private class Setup(scope: TestScope, me: String) {
        val transport = FakeTransport()
        val tones = FakeTones()
        val mic = mutableListOf<Boolean>()
        val controller = PttFloorController(
            ownUserId = me,
            transport = transport,
            microphone = { mic += it },
            tones = tones,
            scope = scope.backgroundScope,
            clock = { scope.testScheduler.currentTime + 1_700_000_000_000 },
        )
    }

    private fun TestScope.setup() = Setup(this, me).also {
        it.controller.start()
        runCurrent()
    }

    @Test
    fun `press takes the floor, unmutes, sends take then wake, release mutes and sends release`() = runTest {
        val s = setup()
        s.controller.press()
        runCurrent()
        assertThat(s.mic).containsExactly(true)
        assertThat(s.tones.played).containsExactly("start")
        assertThat(s.controller.state.value).isInstanceOf(Floor.Transmitting::class.java)
        assertThat(s.transport.sent.single().action).isEqualTo(PsstPttFloorAction.TAKE)
        assertThat(s.transport.wakes).isEqualTo(1)
        val seq = s.transport.sent.single().seq

        s.controller.release()
        runCurrent()
        assertThat(s.mic).containsExactly(true, false).inOrder()
        assertThat(s.tones.played).containsExactly("start", "end").inOrder()
        assertThat(s.transport.sent.last()).isEqualTo(PsstPttFloorEvent.release(seq))
        assertThat(s.transport.wakes).isEqualTo(1)
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
    }

    @Test
    fun `somebody talking - press is busy and does not unmute`() = runTest {
        val s = setup()
        s.transport.events.emit(PttFloorIncoming(alice, PsstPttFloorEvent.take(3), serverTimestamp = 1))
        runCurrent()
        assertThat(s.tones.played).containsExactly("start")
        assertThat(s.controller.state.value).isEqualTo(Floor.Receiving("Alica", alice))

        s.controller.press()
        runCurrent()
        assertThat(s.mic).isEmpty()
        assertThat(s.transport.sent).isEmpty()
        assertThat(s.tones.played).containsExactly("start", "busy").inOrder()
        assertThat(s.controller.state.value).isEqualTo(Floor.Busy("Alica", alice))

        s.controller.release()
        runCurrent()
        assertThat(s.controller.state.value).isEqualTo(Floor.Receiving("Alica", alice))

        s.transport.events.emit(PttFloorIncoming(alice, PsstPttFloorEvent.release(3), serverTimestamp = 2))
        runCurrent()
        assertThat(s.tones.played).containsExactly("start", "busy", "end").inOrder()
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
    }

    @Test
    fun `lost conflict - mute at once, busy tone, release`() = runTest {
        val s = setup()
        s.controller.press()
        runCurrent()
        val seq = s.transport.sent.single().seq
        val now = testScheduler.currentTime + 1_700_000_000_000
        // My take reached the server after Alice's one.
        s.transport.events.emit(PttFloorIncoming(alice, PsstPttFloorEvent.take(9), serverTimestamp = now - 10))
        s.transport.events.emit(PttFloorIncoming(me, PsstPttFloorEvent.take(seq), serverTimestamp = now))
        runCurrent()
        assertThat(s.mic).containsExactly(true, false).inOrder()
        assertThat(s.tones.played).containsExactly("start", "busy").inOrder()
        assertThat(s.transport.sent.last()).isEqualTo(PsstPttFloorEvent.release(seq))
        assertThat(s.controller.state.value).isEqualTo(Floor.Receiving("Alica", alice))
    }

    @Test
    fun `won conflict - keep transmitting`() = runTest {
        val s = setup()
        s.controller.press()
        runCurrent()
        val seq = s.transport.sent.single().seq
        val now = testScheduler.currentTime + 1_700_000_000_000
        s.transport.events.emit(PttFloorIncoming(me, PsstPttFloorEvent.take(seq), serverTimestamp = now))
        s.transport.events.emit(PttFloorIncoming(alice, PsstPttFloorEvent.take(9), serverTimestamp = now + 10))
        runCurrent()
        assertThat(s.mic).containsExactly(true)
        assertThat(s.controller.state.value).isInstanceOf(Floor.Transmitting::class.java)
    }

    @Test
    fun `automatic release after 60 seconds`() = runTest {
        val s = setup()
        s.controller.press()
        runCurrent()
        advanceTimeBy(59_000)
        runCurrent()
        assertThat((s.controller.state.value as Floor.Transmitting).secondsLeft).isEqualTo(1)
        advanceTimeBy(1_500)
        runCurrent()
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
        assertThat(s.mic).containsExactly(true, false).inOrder()
        assertThat(s.transport.sent.map { it.action }).containsExactly(PsstPttFloorAction.TAKE, PsstPttFloorAction.RELEASE).inOrder()
    }

    @Test
    fun `toggle from the notification`() = runTest {
        val s = setup()
        s.controller.toggle()
        runCurrent()
        assertThat(s.controller.state.value).isInstanceOf(Floor.Transmitting::class.java)
        s.controller.toggle()
        runCurrent()
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
    }

    @Test
    fun `a take that cannot be sent stops the transmission`() = runTest {
        val s = setup()
        s.transport.failSends = true
        s.controller.press()
        runCurrent()
        assertThat(s.mic).containsExactly(true, false).inOrder()
        assertThat(s.transport.wakes).isEqualTo(0)
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
        assertThat(s.controller.sendFailure.value).isEqualTo(SendFailure.OTHER)
    }

    @Test
    fun `an unsigned own device - the take fails visibly, the floor is released, the next press clears it`() = runTest {
        val s = setup()
        s.transport.failSends = true
        s.transport.failure = PsstUnsignedDeviceException(isOwnAccount = true)
        s.controller.press()
        runCurrent()
        assertThat(s.controller.sendFailure.value).isEqualTo(SendFailure.OWN_UNSIGNED_DEVICE)
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
        assertThat(s.mic).containsExactly(true, false).inOrder()
        assertThat(s.tones.played).containsExactly("start", "end").inOrder()
        // Still holding the button: the release finds nothing to stop.
        s.controller.release()
        runCurrent()
        assertThat(s.mic).containsExactly(true, false).inOrder()
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)

        s.transport.failSends = false
        s.controller.press()
        assertThat(s.controller.sendFailure.value).isNull()
        runCurrent()
        assertThat(s.controller.state.value).isInstanceOf(Floor.Transmitting::class.java)
        assertThat(s.transport.sent.single().action).isEqualTo(PsstPttFloorAction.TAKE)
    }

    @Test
    fun `a take that fails after a quick release is still reported, dismiss hides it`() = runTest {
        val s = setup()
        s.transport.failSends = true
        s.transport.failure = PsstUnsignedDeviceException(isOwnAccount = false)
        s.controller.press()
        s.controller.release()
        runCurrent()
        assertThat(s.controller.sendFailure.value).isEqualTo(SendFailure.MEMBER_UNSIGNED_DEVICE)
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
        s.controller.dismissSendFailure()
        assertThat(s.controller.sendFailure.value).isNull()
    }

    @Test
    fun `stop while transmitting still sends the release`() = runTest {
        val s = setup()
        s.controller.press()
        runCurrent()
        s.controller.stop()
        assertThat(s.transport.sent.map { it.action }).containsExactly(PsstPttFloorAction.TAKE, PsstPttFloorAction.RELEASE).inOrder()
        assertThat(s.mic.last()).isFalse()
    }

    @Test
    fun `a holder who left the session no longer holds the floor`() = runTest {
        val s = setup()
        s.transport.events.emit(PttFloorIncoming(alice, PsstPttFloorEvent.take(3), serverTimestamp = 1))
        runCurrent()
        s.transport.activeMembers.value = setOf(me)
        advanceTimeBy(11_000)
        runCurrent()
        assertThat(s.controller.state.value).isEqualTo(Floor.Idle)
    }
}
