/*
 * PSST (R-2701, F): the walkie-talkie of a session — the parent state, the admin toggle (creates the PTT room, or
 * reuses the known one), connecting, and the check of the rooms that look like PTT rooms.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.call.api.CurrentCall
import io.element.android.features.call.api.CurrentCallService
import io.element.android.features.psstl2b.api.PsstL2bService
import io.element.android.features.psstptt.api.PsstPttConnectError
import io.element.android.features.psstptt.api.PsstPttConnectException
import io.element.android.features.psstptt.api.PsstPttService
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.room.psst.PsstCredentialsProvider
import io.element.android.libraries.matrix.api.room.psst.community.PsstCommunityMatrixService
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.matrix.api.widget.CallWidgetSettingsProvider
import io.element.android.libraries.network.useragent.UserAgentProvider
import io.element.android.libraries.preferences.api.store.AppPreferencesStore
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstptt.PsstPttEventType
import io.element.android.libraries.psstptt.PsstPttSpecs
import io.element.android.libraries.psstptt.PsstPttState
import io.element.android.services.appnavstate.api.AppForegroundStateService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstPttService(
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    private val raw: PsstCommunityMatrixService,
    private val l2a: PsstL2aMatrixService,
    private val l2b: PsstL2bService,
    private val registry: PsstPttRoomRegistry,
    private val host: PsstPttSessionHost,
    private val credentialsProvider: PsstCredentialsProvider,
    private val callWidgetSettingsProvider: CallWidgetSettingsProvider,
    private val appPreferencesStore: AppPreferencesStore,
    private val userAgentProvider: UserAgentProvider,
    private val appForegroundStateService: AppForegroundStateService,
    private val currentCallService: CurrentCallService,
) : PsstPttService {
    private val http by lazy { PttHttp(matrixClient, credentialsProvider) }
    private val checked = ConcurrentHashMap.newKeySet<String>()

    override fun stateFlow(parentId: RoomId): Flow<PsstPttState?> =
        l2a.stateContentFlow(parentId, PsstPttEventType.PTT)
            .map { PsstPttState.fromJson(it) }
            .onEach { state -> state?.roomID?.let { registry.setLastPttRoom(parentId, RoomId(it)) } }

    override suspend fun setEnabled(parentId: RoomId, enabled: Boolean): Result<Unit> = runCatching {
        if (!enabled) {
            l2a.sendState(parentId, PsstPttEventType.PTT, PsstPttState.Off.json).getOrThrow()
            return@runCatching
        }
        val current = raw.fetchState(parentId, PsstPttEventType.PTT).getOrNull()?.let(PsstPttState::fromJson)
        val pttRoomId = current?.roomID?.let(::RoomId)
            ?: registry.lastPttRoom(parentId)
            ?: raw.createRoom(PsstJson.string(PsstPttSpecs.createRoomBody(parentId.value))).getOrThrow()
        registry.setLastPttRoom(parentId, pttRoomId)
        // The creator stays in the PTT room (it lets the members in, see PttSession) and never gets its notifications.
        http.setSilentPushRule(pttRoomId).onFailure { Timber.w(it, "PSST: PTT push rule not set") }
        l2a.sendState(parentId, PsstPttEventType.PTT, PsstPttState.on(pttRoomId.value).json).getOrThrow()
    }.onFailure { Timber.e(it, "PSST: walkie-talkie not changed") }

    override suspend fun connect(parentId: RoomId, roomName: String): Result<Unit> = runCatching {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw PsstPttConnectException(PsstPttConnectError.NO_MICROPHONE_PERMISSION)
        }
        if (currentCallService.currentCall.value != CurrentCall.None) throw PsstPttConnectException(PsstPttConnectError.IN_CALL)
        if (host.sessionOf(parentId.value) != null) return@runCatching
        val state = PsstPttState.fromJson(l2a.refreshStateContent(parentId, PsstPttEventType.PTT))
        val pttRoomId = state?.takeIf { it.isUsable }?.roomID?.let(::RoomId) ?: throw PsstPttConnectException(PsstPttConnectError.NOT_ENABLED)
        registry.setLastPttRoom(parentId, pttRoomId)
        val deps = PttSessionDeps(
            context = context,
            matrixClient = matrixClient,
            raw = raw,
            registry = registry,
            http = http,
            callWidgetSettingsProvider = callWidgetSettingsProvider,
            customElementCallBaseUrl = appPreferencesStore.getCustomElementCallBaseUrlFlow().firstOrNull(),
            userAgent = userAgentProvider.provide(),
            languageTag = Locale.getDefault().toLanguageTag(),
            appForegroundStateService = appForegroundStateService,
            parentState = stateFlow(parentId),
            refreshParentState = { l2a.refreshStateContent(parentId, PsstPttEventType.PTT) },
            displayName = ::displayName,
        )
        host.run(PttSession(parentId, pttRoomId, roomName, deps, host.scope, onEnded = host::ended))
    }.onFailure { Timber.w(it, "PSST: walkie-talkie connect") }

    /**
     * PSST (R-2701-UX, A0.4): the device stays in a PTT room after disconnecting; it leaves it when it left the parent, or
     * when the parent turned the walkie-talkie off (the creator stays then: it lets the members in when it is turned on
     * again).
     */
    private suspend fun leaveUnusedPttRooms(infos: List<RoomInfo>) {
        val byId = infos.associateBy { it.id }
        registry.knownParents().forEach { (parentId, pttRoomId) ->
            val ptt = byId[pttRoomId]?.takeIf { it.currentUserMembership == CurrentUserMembership.JOINED } ?: return@forEach
            if (host.sessionOf(parentId.value) != null || !leaving.add(pttRoomId.value)) return@forEach
            // The SDK's store, not the (maybe still loading) room list: a parent that is not known yet is not "left".
            val parentMembership = matrixClient.getRoomInfo(parentId).getOrNull()?.currentUserMembership
            val parentLeft = parentMembership == CurrentUserMembership.LEFT || parentMembership == CurrentUserMembership.BANNED
            val state = PsstPttState.fromJson(l2a.cachedStateContent(parentId, PsstPttEventType.PTT))
            val turnedOff = isPttTurnedOff(state, pttRoomId.value)
            val isCreator = ptt.creators.any { it == matrixClient.sessionId }
            if (parentLeft || turnedOff && !isCreator) {
                Timber.i("PSST: leaving the PTT room $pttRoomId (parent left=$parentLeft, off=$turnedOff)")
                matrixClient.getRoom(pttRoomId)?.leave()?.onFailure { Timber.w(it, "PSST: PTT room not left") }
            }
            leaving.remove(pttRoomId.value)
        }
    }

    private val leaving = ConcurrentHashMap.newKeySet<String>()

    /** „Hovorí <meno>“: my custom name (L2-19) or the display name. */
    private suspend fun displayName(room: JoinedRoom, userId: String): String {
        val original = room.userDisplayName(UserId(userId)).getOrNull()
        return l2b.personName(UserId(userId), original) ?: original ?: userId
    }

    override suspend fun runWhileVisible() {
        matrixClient.roomListService.allRooms.summaries.collect { summaries ->
            leaveUnusedPttRooms(summaries.map { it.info })
            summaries.map { it.info }.filter { registry.needsCheck(it) && checked.add(it.id.value) }.forEach { info ->
                raw.fetchState(info.id, PsstPttEventType.ROOM_CREATE).onSuccess { create ->
                    if (PsstPttSpecs.isPttRoomCreate(create)) registry.markPttRoom(info.id) else registry.markNotPttRoom(info.id)
                }.onFailure {
                    // Checked again on the next start.
                    checked.remove(info.id.value)
                }
            }
        }
    }
}
