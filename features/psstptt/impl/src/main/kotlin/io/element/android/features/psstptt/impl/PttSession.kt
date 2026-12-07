/*
 * PSST (R-2701, F): one connected walkie-talkie.
 *
 *   join     the PTT room (restricted to the parent's members) + the silent room push rule
 *   connect  the foreground service (type microphone), the MatrixRTC session through the call stack (PttCallWidget:
 *            audio only, no UI), the microphone muted until the button is held
 *   floor    PttFloorController (take / release events, tones, 60 s maximum, conflicts), wake call after a take
 *   leave    release, hang up, stop the service. PSST (R-2701-UX, A0.4): the device stays joined in the PTT room
 *            (silent push rule), so the Walkie-talkie list shows who is connected and who speaks; it leaves the PTT
 *            room only when the parent turns the walkie-talkie off (here) or when it leaves the parent
 *            (DefaultPsstPttService.runWhileVisible)
 *
 * Sync keeps running in the background while connected (AppForegroundStateService "in call"), so floor events and the
 * audio arrive with the screen locked.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.content.Context
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.features.psstptt.api.PsstPttSessionState.Connection
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.matrix.api.widget.CallWidgetSettingsProvider
import io.element.android.libraries.psstptt.PsstPttEventType
import io.element.android.libraries.psstptt.PsstPttFloorEvent
import io.element.android.libraries.psstptt.PsstPttState
import io.element.android.services.appnavstate.api.AppForegroundStateService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** What a session needs from its Matrix session and the app. */
class PttSessionDeps(
    val context: Context,
    val matrixClient: MatrixClient,
    val raw: PsstCommunityMatrixService,
    val registry: PsstPttRoomRegistry,
    val http: PttHttp,
    val callWidgetSettingsProvider: CallWidgetSettingsProvider,
    val customElementCallBaseUrl: String?,
    val userAgent: String,
    val languageTag: String?,
    val appForegroundStateService: AppForegroundStateService,
    val parentState: Flow<PsstPttState?>,
    /** PSST (R-2701): re-reads the parent's state from the homeserver (it updates [parentState]). */
    val refreshParentState: suspend () -> Unit = {},
    val displayName: suspend (room: JoinedRoom, userId: String) -> String,
)

class PttSession(
    val parentId: RoomId,
    val pttRoomId: RoomId,
    roomName: String,
    private val deps: PttSessionDeps,
    appScope: CoroutineScope,
    private val onEnded: (PttSession) -> Unit,
) {
    private val scope = CoroutineScope(appScope.coroutineContext + SupervisorJob() + Dispatchers.Main)
    private val client = deps.matrixClient
    private val _state = MutableStateFlow(
        PsstPttSessionState(
            sessionId = client.sessionId,
            parentRoomId = parentId,
            pttRoomId = pttRoomId,
            roomName = roomName,
            connection = Connection.JOINING,
            floor = PsstPttSessionState.Floor.Idle,
        )
    )
    val state: StateFlow<PsstPttSessionState> = _state

    private val audio = PttAudio(deps.context)
    private var room: JoinedRoom? = null
    private var widget: PttCallWidget? = null
    private var floor: PttFloorController? = null
    private var isStopping = false

    /** What the widget's microphone should be: on only while this device transmits. */
    private var desiredAudio = false
    private var audioRetries = 0

    fun start() {
        scope.launch {
            runCatching { connect() }.onFailure {
                Timber.e(it, "PSST: walkie-talkie not connected")
                _state.update { state -> state.copy(connection = Connection.FAILED) }
                delay(FAILED_DISPLAY_MS)
                stop()
            }
        }
    }

    private suspend fun connect() {
        // The foreground service first, while the app is in the foreground (Android 12+ refuses it later).
        PsstPttForegroundService.start(deps.context)
        keepSyncing()
        // 1. Join the PTT room (restricted: a member of the parent may join) and mute its notifications.
        val membership = client.getRoomInfo(pttRoomId).getOrNull()?.currentUserMembership
        if (membership != CurrentUserMembership.JOINED) {
            client.joinRoomByIdOrAlias(pttRoomId.toRoomIdOrAlias(), listOf(client.userIdServerName())).getOrThrow()
        }
        deps.registry.markPttRoom(pttRoomId)
        deps.registry.setLastPttRoom(parentId, pttRoomId)
        scope.launch { deps.http.setSilentPushRule(pttRoomId).onFailure { Timber.w(it, "PSST: PTT push rule not set") } }
        val joined = awaitJoinedRoom() ?: error("PTT room not available")
        room = joined

        // 2. The foreground service and the muted MatrixRTC session.
        _state.update { it.copy(connection = Connection.CONNECTING) }
        audio.activate()
        val callWidget = PttCallWidget(
            context = deps.context,
            room = joined,
            callWidgetSettingsProvider = deps.callWidgetSettingsProvider,
            customBaseUrl = deps.customElementCallBaseUrl,
            userAgent = deps.userAgent,
            languageTag = deps.languageTag,
            scope = scope,
            listener = widgetListener,
        )
        widget = callWidget
        callWidget.start().getOrThrow()

        // 3. Floor control.
        val controller = PttFloorController(
            ownUserId = client.sessionId.value,
            transport = transport(joined),
            microphone = { enabled ->
                desiredAudio = enabled
                audioRetries = 0
                if (enabled) audio.holdSystemMicMute(false)
                widget?.setAudioEnabled(enabled)
            },
            tones = audio,
            scope = scope,
            clock = System::currentTimeMillis,
        )
        floor = controller
        controller.start()
        controller.state.onEach { floorState -> _state.update { it.copy(floor = floorState) } }.launchIn(scope)
        controller.sendFailure.onEach { failure -> _state.update { it.copy(sendFailure = failure) } }.launchIn(scope)

        // Turned off by an admin (also on another device: the state is re-read while connected): disconnect.
        deps.parentState.filter { isPttTurnedOff(it, pttRoomId.value) }.onEach { stop(leavePttRoom = true) }.launchIn(scope)
        scope.launchParentStateRefresh { deps.refreshParentState() }

        // Element Call did not join in time.
        scope.launch {
            delay(JOIN_TIMEOUT_MS)
            if (_state.value.connection != Connection.CONNECTED) {
                Timber.w("PSST: Element Call did not join the walkie-talkie in time")
                _state.update { it.copy(connection = Connection.FAILED) }
                delay(FAILED_DISPLAY_MS)
                stop()
            }
        }
    }

    private val widgetListener = object : PttCallWidget.Listener {
        override fun onJoined() {
            _state.update { it.copy(connection = Connection.CONNECTED) }
            audio.route()
            widget?.setAudioEnabled(desiredAudio)
        }

        override fun onHangUp() {
            scope.launch { stop() }
        }

        override fun onAudioReported(enabled: Boolean) {
            if (enabled == desiredAudio) {
                // Element Call confirmed the mute: the system-wide guard is no longer needed.
                if (!enabled) audio.holdSystemMicMute(false)
                return
            }
            if (audioRetries++ < MAX_AUDIO_RETRIES) widget?.setAudioEnabled(desiredAudio)
        }

        override fun onError(message: String) {
            Timber.w("PSST: walkie-talkie widget error $message")
            _state.update { it.copy(connection = Connection.FAILED) }
            scope.launch { stop() }
        }
    }

    private fun transport(joined: JoinedRoom) = object : PttFloorTransport {
        override suspend fun send(event: PsstPttFloorEvent): Result<Unit> =
            deps.raw.sendEvent(pttRoomId, PsstPttEventType.FLOOR, event.json).map { }

        override val events: Flow<PttFloorIncoming> = deps.raw.liveEvents(pttRoomId, PsstPttEventType.FLOOR).mapNotNull { raw ->
            PsstPttFloorEvent.fromJson(raw.contentJson)?.let { PttFloorIncoming(raw.sender, it, raw.timestamp) }
        }

        override val activeMembers: Flow<Set<String>> =
            joined.roomInfoFlow.map { info -> info.activeRoomCallParticipants.map { it.value }.toSet() }.distinctUntilChanged()

        override suspend fun displayName(userId: String): String = deps.displayName(joined, userId)

        override fun wake() {
            scope.launch { deps.http.wake(pttRoomId).onFailure { Timber.d("PSST: wake ignored: ${it.message}") } }
        }
    }

    /** The sync keeps running in the background while connected (as during a call). */
    private fun keepSyncing() {
        deps.appForegroundStateService.updateIsInCallState(true)
        deps.appForegroundStateService.isInCall.filter { !it && !isStopping }.onEach {
            deps.appForegroundStateService.updateIsInCallState(true)
        }.launchIn(scope)
    }

    private suspend fun awaitJoinedRoom(): JoinedRoom? {
        repeat(JOINED_ROOM_ATTEMPTS) {
            client.getJoinedRoom(pttRoomId)?.let { return it }
            delay(JOINED_ROOM_DELAY_MS)
        }
        return null
    }

    fun press() {
        if (_state.value.connection == Connection.CONNECTED) floor?.press()
    }

    fun release() {
        floor?.release()
    }

    fun dismissSendFailure() {
        floor?.dismissSendFailure()
    }

    fun toggleTalk() {
        if (_state.value.connection == Connection.CONNECTED || floor?.state?.value is PsstPttSessionState.Floor.Transmitting) floor?.toggle()
    }

    /** Release, hang up, stop the service; [leavePttRoom] only when the walkie-talkie was turned off (A0.4). */
    suspend fun stop(leavePttRoom: Boolean = false) = withContext(NonCancellable + Dispatchers.Main) {
        if (isStopping) return@withContext
        isStopping = true
        floor?.stop()
        widget?.let { callWidget ->
            callWidget.hangUp()
            delay(HANGUP_DELAY_MS)
            callWidget.destroy()
        }
        widget = null
        audio.deactivate()
        deps.appForegroundStateService.updateIsInCallState(false)
        PsstPttForegroundService.stop(deps.context)
        val joined = room
        room = null
        // The creator never leaves: a restricted room needs a joined member who may invite to let the next one in.
        val isCreator = joined?.info()?.creators?.any { it == client.sessionId } == true
        if (leavePttRoom && !isCreator) {
            client.getRoom(pttRoomId)?.leave()?.onFailure { Timber.w(it, "PSST: PTT room not left") }
        }
        joined?.destroy()
        onEnded(this@PttSession)
        scope.cancel()
    }

    private companion object {
        const val JOINED_ROOM_ATTEMPTS = 30
        const val JOINED_ROOM_DELAY_MS = 500L
        const val JOIN_TIMEOUT_MS = 30_000L
        const val HANGUP_DELAY_MS = 600L
        const val FAILED_DISPLAY_MS = 3_000L
        const val MAX_AUDIO_RETRIES = 5
    }
}
