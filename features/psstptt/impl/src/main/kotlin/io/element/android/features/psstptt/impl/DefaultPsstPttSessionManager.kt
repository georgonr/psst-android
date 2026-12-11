/*
 * PSST (R-2701, F): the one connected walkie-talkie of the app (any session). A call (started or answered) disconnects
 * it, as the call needs the microphone and the audio route.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.call.api.CurrentCall
import io.element.android.features.call.api.CurrentCallService
import io.element.android.features.psstptt.api.PsstPttSessionManager
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.libraries.di.annotations.AppCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the session-scoped service uses to run a session. */
interface PsstPttSessionHost : PsstPttSessionManager {
    /** The scope sessions live in (they outlive the screens). */
    val scope: CoroutineScope

    /** Stops the running session (if any) and starts [session]. */
    suspend fun run(session: PttSession)

    /** The running session of [parentId] (null = none). */
    fun sessionOf(parentId: String): PttSession?

    /** Called by a session when it ended (by itself or after [disconnect]). */
    fun ended(session: PttSession)
}

@OptIn(ExperimentalCoroutinesApi::class)
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultPsstPttSessionManager(
    @AppCoroutineScope override val scope: CoroutineScope,
    currentCallService: CurrentCallService,
    // PSST (A-PUSH): remembered while connected, for the walkie-talkie wake push
    private val lastConnection: PsstPttLastConnection,
) : PsstPttSessionHost {
    private val active = MutableStateFlow<PttSession?>(null)

    override val state: StateFlow<PsstPttSessionState?> = active
        .flatMapLatest { session -> session?.state ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    init {
        currentCallService.currentCall.filter { it != CurrentCall.None }.onEach { disconnect() }.launchIn(scope)
    }

    override suspend fun run(session: PttSession) {
        active.value?.stop()
        active.value = session
        session.state.value.let {
            lastConnection.set(PsstPttConnection(it.sessionId.value, it.parentRoomId.value, it.pttRoomId?.value, it.roomName))
        }
        session.start()
    }

    override fun ended(session: PttSession) {
        lastConnection.clear(session.parentId.value)
        if (active.value === session) active.value = null
    }

    override fun sessionOf(parentId: String): PttSession? = active.value?.takeIf { it.parentId.value == parentId }

    override fun disconnect() {
        val session = active.value ?: return
        scope.launch { session.stop() }
    }

    override fun press() {
        active.value?.press()
    }

    override fun release() {
        active.value?.release()
    }

    override fun toggleTalk() {
        active.value?.toggleTalk()
    }

    override fun dismissSendFailure() {
        active.value?.dismissSendFailure()
    }
}

/** The other features' view of the host. */
@ContributesBinding(AppScope::class)
class DefaultPsstPttSessionManagerApi(
    host: PsstPttSessionHost,
) : PsstPttSessionManager by host
