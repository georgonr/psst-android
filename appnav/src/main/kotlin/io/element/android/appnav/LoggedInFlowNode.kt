/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.appnav

import android.os.Parcelable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.bumble.appyx.core.composable.PermanentChild
import com.bumble.appyx.core.lifecycle.subscribe
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.navigation.NavElements
import com.bumble.appyx.core.navigation.NavKey
import com.bumble.appyx.core.navigation.model.permanent.PermanentNavModel
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import com.bumble.appyx.navmodel.backstack.BackStack
import com.bumble.appyx.navmodel.backstack.BackStack.State.ACTIVE
import com.bumble.appyx.navmodel.backstack.BackStack.State.CREATED
import com.bumble.appyx.navmodel.backstack.BackStack.State.STASHED
import com.bumble.appyx.navmodel.backstack.BackStackElement
import com.bumble.appyx.navmodel.backstack.BackStackElements
import com.bumble.appyx.navmodel.backstack.operation.BackStackOperation
import com.bumble.appyx.navmodel.backstack.operation.Push
import com.bumble.appyx.navmodel.backstack.operation.pop
import com.bumble.appyx.navmodel.backstack.operation.push
import com.bumble.appyx.navmodel.backstack.operation.replace
import com.bumble.appyx.navmodel.backstack.operation.singleTop
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.appnav.loggedin.LoggedInNode
import io.element.android.appnav.loggedin.MediaPreviewConfigMigration
import io.element.android.appnav.loggedin.SendQueues
import io.element.android.appnav.room.RoomFlowNode
import io.element.android.appnav.room.RoomNavigationTarget
import io.element.android.appnav.room.joined.JoinedRoomLoadedFlowNode
import io.element.android.compound.colors.SemanticColorsLightDark
import io.element.android.features.callnative.api.NativeCallHost
import io.element.android.features.createroom.api.CreateRoomEntryPoint
import io.element.android.features.psstcommunity.api.PsstCommunityCreateEntryPoint
import io.element.android.features.enterprise.api.EnterpriseService
import io.element.android.features.enterprise.api.SessionEnterpriseService
import io.element.android.features.ftue.api.FtueEntryPoint
import io.element.android.features.ftue.api.state.FtueService
import io.element.android.features.ftue.api.state.FtueState
import io.element.android.features.home.api.HomeEntryPoint
import io.element.android.features.linknewdevice.api.LinkNewDeviceEntryPoint
import io.element.android.features.location.api.LocalMapTilerConfig
import io.element.android.features.location.api.LocationService
import io.element.android.features.location.api.live.ActiveLiveLocationShareManager
import io.element.android.features.lora.api.LoRaEntryPoint
import io.element.android.features.lora.api.PsstLoRaService
import io.element.android.features.psstptt.api.LocalPsstWalkieUi
import io.element.android.features.psstptt.api.PsstPttService
import io.element.android.features.psstptt.api.PsstWalkieEntryPoint
import io.element.android.features.psstptt.api.PsstWalkieRequest
import io.element.android.features.psstptt.api.PsstWalkieUi
import io.element.android.features.networkmonitor.api.NetworkMonitor
import io.element.android.features.networkmonitor.api.NetworkStatus
import io.element.android.features.networkmonitor.api.ui.ConnectivityIndicatorContainer
import io.element.android.features.preferences.api.PreferencesEntryPoint
import io.element.android.features.roomdirectory.api.RoomDescription
import io.element.android.features.roomdirectory.api.RoomDirectoryEntryPoint
import io.element.android.features.securebackup.api.SecureBackupEntryPoint
import io.element.android.features.startchat.api.StartChatEntryPoint
import io.element.android.features.userprofile.api.UserProfileEntryPoint
import io.element.android.features.verifysession.api.IncomingVerificationEntryPoint
import io.element.android.libraries.architecture.BackstackView
import io.element.android.libraries.architecture.BaseFlowNode
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.createNode
import io.element.android.libraries.architecture.waitForChildAttached
import io.element.android.libraries.architecture.waitForNavTargetAttached
import io.element.android.libraries.core.meta.BuildMeta
import io.element.android.libraries.designsystem.theme.ElementThemeApp
import io.element.android.libraries.designsystem.utils.snackbar.SnackbarDispatcher
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.featureflag.api.FeatureFlagService
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.RoomIdOrAlias
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.sync.SyncService
import io.element.android.libraries.matrix.api.verification.VerificationRequest
import io.element.android.libraries.preferences.api.store.AppPreferencesStore
import io.element.android.libraries.push.api.notifications.conversations.NotificationConversationService
import io.element.android.libraries.ui.common.nodes.EmptyState
import io.element.android.libraries.ui.common.nodes.emptyNode
import io.element.android.services.analytics.api.AnalyticsLongRunningTransaction
import io.element.android.services.analytics.api.AnalyticsService
import io.element.android.services.analytics.api.watchers.AnalyticsRoomListStateWatcher
import io.element.android.services.appnavstate.api.AppNavigationStateService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.parcelize.Parcelize
import timber.log.Timber
import java.util.Optional
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import im.vector.app.features.analytics.plan.JoinedRoom as JoinedRoomAnalyticsEvent

// The maximum number of room nodes that should be kept in the backstack at the same time.
// Having 5 rooms in the backstack seems reasonable and shouldn't grow the saved state size too much.
private const val MAX_ROOM_NODE_COUNT = 5

@ContributesNode(SessionScope::class)
@AssistedInject
class LoggedInFlowNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val homeEntryPoint: HomeEntryPoint,
    private val preferencesEntryPoint: PreferencesEntryPoint,
    private val startChatEntryPoint: StartChatEntryPoint,
    private val appNavigationStateService: AppNavigationStateService,
    private val secureBackupEntryPoint: SecureBackupEntryPoint,
    private val userProfileEntryPoint: UserProfileEntryPoint,
    private val ftueEntryPoint: FtueEntryPoint,
    private val linkNewDeviceEntryPoint: LinkNewDeviceEntryPoint,
    @SessionCoroutineScope
    private val sessionCoroutineScope: CoroutineScope,
    private val ftueService: FtueService,
    private val roomDirectoryEntryPoint: RoomDirectoryEntryPoint,
    // PSST (D99)
    private val loRaEntryPoint: LoRaEntryPoint,
    private val matrixClient: MatrixClient,
    private val sendingQueue: SendQueues,
    private val nativeCallHost: NativeCallHost,
    private val incomingVerificationEntryPoint: IncomingVerificationEntryPoint,
    private val mediaPreviewConfigMigration: MediaPreviewConfigMigration,
    private val sessionEnterpriseService: SessionEnterpriseService,
    private val networkMonitor: NetworkMonitor,
    private val notificationConversationService: NotificationConversationService,
    private val syncService: SyncService,
    private val enterpriseService: EnterpriseService,
    private val appPreferencesStore: AppPreferencesStore,
    private val featureFlagService: FeatureFlagService,
    private val buildMeta: BuildMeta,
    snackbarDispatcher: SnackbarDispatcher,
    private val analyticsService: AnalyticsService,
    private val analyticsRoomListStateWatcher: AnalyticsRoomListStateWatcher,
    private val createRoomEntryPoint: CreateRoomEntryPoint,
    // PSST (R-2701): "New community" replaces the upstream space creation
    private val psstCommunityCreateEntryPoint: PsstCommunityCreateEntryPoint,
    // PSST (R-2701-UX, A): the walkie room screen and the create flow, opened from any screen of the session
    private val psstWalkieEntryPoint: PsstWalkieEntryPoint,
    private val psstWalkieUi: PsstWalkieUi,
    // PSST (A-PUSH): connect from the walkie-talkie call notification
    private val psstPttService: PsstPttService,
    // PSST (LORA-CORE): the session's LoRa (psstCore) service: radio, cards, channels, notices
    private val psstLoRaService: PsstLoRaService,
    private val activeLiveLocationShareManager: ActiveLiveLocationShareManager,
    private val locationService: LocationService,
    private val loggedInEventProcessorFactory: LoggedInEventProcessor.Factory,
) : BaseFlowNode<LoggedInFlowNode.NavTarget>(
    backstack = BackStack(
        initialElement = NavTarget.Placeholder,
        savedStateMap = buildContext.savedStateMap,
    ),
    permanentNavModel = PermanentNavModel(
        navTargets = setOf(NavTarget.LoggedInPermanent),
        savedStateMap = buildContext.savedStateMap,
    ),
    buildContext = buildContext,
    plugins = plugins
) {
    interface Callback : Plugin {
        fun navigateToBugReport()
        fun navigateToAddAccount()
        fun navigateToSession(sessionId: SessionId)
    }

    private val callback: Callback = callback()
    private val loggedInFlowProcessor = loggedInEventProcessorFactory.create(snackbarDispatcher)

    /**
     * Display the incoming verification request, the app is expected to be in foreground.
     */
    fun onIncomingVerificationRequest(verificationRequest: VerificationRequest.Incoming) {
        lifecycleScope.launch {
            // Wait for the RoomList UI to be ready so the incoming verification screen can be displayed on top of it
            // Otherwise, the RoomList UI may be incorrectly displayed on top
            // PSST (D81): also on top of the FTUE, so a new, unverified device can answer a verification started by
            // an already verified device (it is still on "Confirm your digital identity" then, without Home)
            withTimeout(5.seconds) {
                backstack.elements.first { elements ->
                    elements.any { it.key.navTarget == NavTarget.Home || it.key.navTarget == NavTarget.Ftue }
                }
            }

            backstack.singleTop(NavTarget.IncomingVerificationRequest(verificationRequest))
        }
    }

    override fun onBuilt() {
        super.onBuilt()
        lifecycleScope.launch {
            sessionEnterpriseService.init()
            activeLiveLocationShareManager.setup()
        }
        lifecycle.subscribe(
            onCreate = {
                analyticsRoomListStateWatcher.start()
                appNavigationStateService.onNavigateToSession(id, matrixClient.sessionId)
                loggedInFlowProcessor.observeEvents(sessionCoroutineScope)
                // PSST (LORA-CORE): reconnects a remembered radio, takes in LoRa messages, sends pending cards
                psstLoRaService.start()
                mediaPreviewConfigMigration()
                sessionCoroutineScope.launch {
                    // Wait for the network to be connected before pre-fetching the max file upload size
                    networkMonitor.connectivity.first { networkStatus -> networkStatus == NetworkStatus.Connected }
                    matrixClient.getMaxFileUploadSize()
                }

                analyticsService.startLongRunningTransaction(AnalyticsLongRunningTransaction.FirstRoomsDisplayed)

                ftueService.state
                    .onEach { ftueState ->
                        when (ftueState) {
                            is FtueState.Unknown -> Unit // Nothing to do
                            is FtueState.Incomplete -> backstack.safeRoot(NavTarget.Ftue)
                            is FtueState.Complete -> backstack.safeRoot(NavTarget.Home)
                        }
                    }
                    .launchIn(lifecycleScope)
            },
            onResume = {
                lifecycleScope.launch {
                    val availableRoomIds = matrixClient.getJoinedRoomIds().getOrNull() ?: return@launch
                    notificationConversationService.onAvailableRoomsChanged(sessionId = matrixClient.sessionId, roomIds = availableRoomIds)
                }
            },
            onDestroy = {
                appNavigationStateService.onLeavingSession(id)
                loggedInFlowProcessor.stopObserving()
                analyticsRoomListStateWatcher.stop()
            }
        )
        setupSendingQueue()
        // PSST (R-2701-UX, A): walkie-talkie requests (tab, header icon, profile button, after creating)
        psstWalkieUi.requests.onEach { request ->
            when (request) {
                is PsstWalkieRequest.Open -> backstack.push(NavTarget.PsstWalkie(request.roomId))
                PsstWalkieRequest.Create -> backstack.push(NavTarget.PsstWalkieCreate)
            }
        }.launchIn(lifecycleScope)
    }

    private fun setupSendingQueue() {
        sendingQueue.launchIn(lifecycleScope)
    }

    sealed interface NavTarget : Parcelable {
        @Parcelize
        data object Placeholder : NavTarget

        @Parcelize
        data object LoggedInPermanent : NavTarget

        @Parcelize
        data object Home : NavTarget

        @Parcelize
        data class Room(
            val roomIdOrAlias: RoomIdOrAlias,
            val serverNames: List<String> = emptyList(),
            val trigger: JoinedRoomAnalyticsEvent.Trigger? = null,
            val roomDescription: RoomDescription? = null,
            val initialElement: RoomNavigationTarget = RoomNavigationTarget.Root(),
            val targetId: UUID = UUID.randomUUID(),
        ) : NavTarget

        @Parcelize
        data class UserProfile(
            val userId: UserId,
        ) : NavTarget

        @Parcelize
        data class Settings(
            val initialElement: PreferencesEntryPoint.InitialTarget = PreferencesEntryPoint.InitialTarget.Root
        ) : NavTarget

        @Parcelize
        data object CreateRoom : NavTarget

        @Parcelize
        data object CreateSpace : NavTarget

        @Parcelize
        data class SecureBackup(
            val initialElement: SecureBackupEntryPoint.InitialTarget = SecureBackupEntryPoint.InitialTarget.Root
        ) : NavTarget

        @Parcelize
        data object Ftue : NavTarget

        @Parcelize
        data object LinkNewDevice : NavTarget

        @Parcelize
        data object RoomDirectory : NavTarget

        // PSST (D99, LORA-CORE): LoRa (psstCore), top level like the room directory
        @Parcelize
        data object LoRa : NavTarget

        // PSST (R-2701-UX, A3): the walkie room screen and „+ Nová vysielačka“
        @Parcelize
        data class PsstWalkie(val roomId: RoomId) : NavTarget

        @Parcelize
        data object PsstWalkieCreate : NavTarget

        @Parcelize
        data class IncomingVerificationRequest(val data: VerificationRequest.Incoming) : NavTarget
    }

    override fun resolve(navTarget: NavTarget, buildContext: BuildContext): Node {
        return when (navTarget) {
            // Rendered while the FtueState is Unknown. Render a loading state rather than nothing at all,
            // since there is no guarantee that this state will be left.
            NavTarget.Placeholder -> emptyNode(buildContext, state = EmptyState(delayBeforeShowingContent = 500.milliseconds))
            NavTarget.LoggedInPermanent -> {
                val callback = object : LoggedInNode.Callback {
                    override fun navigateToNotificationTroubleshoot() {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.NotificationTroubleshoot))
                    }
                }
                createNode<LoggedInNode>(buildContext, listOf(callback))
            }
            NavTarget.Home -> {
                val callback = object : HomeEntryPoint.Callback {
                    override fun navigateToRoom(roomId: RoomId, eventId: EventId?, joinedRoom: JoinedRoom?) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.Root(joinedRoom = joinedRoom, eventId = eventId),
                                clearBackstack = false,
                            )
                        }
                    }

                    override fun navigateToSettings() {
                        backstack.push(NavTarget.Settings())
                    }

                    override fun navigateToCreateRoom() {
                        backstack.push(NavTarget.CreateRoom)
                    }

                    override fun navigateToCreateSpace() {
                        backstack.push(NavTarget.CreateSpace)
                    }

                    override fun navigateToSetUpRecovery() {
                        backstack.push(NavTarget.SecureBackup(initialElement = SecureBackupEntryPoint.InitialTarget.Root))
                    }

                    override fun navigateToEnterRecoveryKey() {
                        backstack.push(NavTarget.SecureBackup(initialElement = SecureBackupEntryPoint.InitialTarget.EnterRecoveryKey))
                    }

                    override fun navigateToRoomSettings(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.Details,
                                clearBackstack = false
                            )
                        }
                    }

                    override fun navigateToBugReport() {
                        callback.navigateToBugReport()
                    }

                    override fun navigateToAddAccount() {
                        callback.navigateToAddAccount()
                    }

                    override fun navigateToSession(sessionId: SessionId) {
                        callback.navigateToSession(sessionId)
                    }

                    override fun navigateToLoRa() {
                        backstack.singleTop(NavTarget.LoRa)
                    }
                }
                homeEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    callback = callback,
                )
            }
            is NavTarget.Room -> {
                val joinedRoomCallback = object : JoinedRoomLoadedFlowNode.Callback {
                    override fun onDone() {
                        backstack.pop()
                    }

                    override fun navigateToRoom(roomId: RoomId, serverNames: List<String>, clearBackStack: Boolean) {
                        lifecycleScope.launch {
                            attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias(), serverNames = serverNames, clearBackstack = clearBackStack)
                        }
                    }

                    override fun handlePermalinkClick(data: PermalinkData, pushToBackstack: Boolean) {
                        when (data) {
                            is PermalinkData.UserLink -> {
                                // Should not happen (handled by MessagesNode)
                                Timber.e("User link clicked: ${data.userId}.")
                            }
                            is PermalinkData.RoomLink -> {
                                if (pushToBackstack) {
                                    lifecycleScope.launch {
                                        attachRoom(
                                            roomIdOrAlias = data.roomIdOrAlias,
                                            serverNames = data.viaParameters,
                                            trigger = JoinedRoomAnalyticsEvent.Trigger.Timeline,
                                            initialElement = RoomNavigationTarget.Root(data.eventId),
                                            clearBackstack = false
                                        )
                                            // PSST (R-2612): a link to a thread of another room opens the thread (channel comments)
                                            .also { roomNode -> data.threadId?.let { roomNode.attachThread(it, null) } }
                                    }
                                } else {
                                    backstack.replace(
                                        NavTarget.Room(
                                            roomIdOrAlias = data.roomIdOrAlias,
                                            serverNames = data.viaParameters,
                                            trigger = JoinedRoomAnalyticsEvent.Trigger.Timeline,
                                            initialElement = RoomNavigationTarget.Root(data.eventId),
                                        )
                                    )
                                }
                            }
                            is PermalinkData.FallbackLink,
                            is PermalinkData.RoomEmailInviteLink -> {
                                // Should not happen (handled by MessagesNode)
                            }
                        }
                    }

                    override fun navigateToGlobalNotificationSettings() {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.NotificationSettings))
                    }

                    override fun navigateToDeveloperSettings() {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.DeveloperSettings))
                    }
                }
                val inputs = RoomFlowNode.Inputs(
                    roomIdOrAlias = navTarget.roomIdOrAlias,
                    roomDescription = Optional.ofNullable(navTarget.roomDescription),
                    serverNames = navTarget.serverNames,
                    trigger = Optional.ofNullable(navTarget.trigger),
                    initialElement = navTarget.initialElement
                )
                createNode<RoomFlowNode>(buildContext, plugins = listOf(inputs, joinedRoomCallback))
            }
            is NavTarget.UserProfile -> {
                val callback = object : UserProfileEntryPoint.Callback {
                    override fun navigateToRoom(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias(), clearBackstack = false)
                        }
                    }
                }
                userProfileEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = UserProfileEntryPoint.Params(userId = navTarget.userId),
                    callback = callback,
                )
            }
            is NavTarget.Settings -> {
                val callback = object : PreferencesEntryPoint.Callback {
                    override fun navigateToAddAccount() {
                        callback.navigateToAddAccount()
                    }

                    override fun navigateToSession(sessionId: SessionId) {
                        callback.navigateToSession(sessionId)
                    }

                    override fun navigateToLinkNewDevice() {
                        backstack.push(NavTarget.LinkNewDevice)
                    }

                    override fun navigateToBugReport() {
                        callback.navigateToBugReport()
                    }

                    override fun navigateToSecureBackup() {
                        backstack.push(NavTarget.SecureBackup())
                    }

                    override fun navigateToRoomNotificationSettings(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.NotificationSettings,
                            )
                        }
                    }

                    override fun navigateToEvent(roomId: RoomId, eventId: EventId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.Root(eventId),
                                clearBackstack = false
                            )
                        }
                    }
                }
                val inputs = PreferencesEntryPoint.Params(navTarget.initialElement)
                preferencesEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = inputs,
                    callback = callback,
                )
            }
            NavTarget.CreateRoom -> {
                val callback = object : StartChatEntryPoint.Callback {
                    override fun onRoomCreated(roomIdOrAlias: RoomIdOrAlias, serverNames: List<String>) {
                        backstack.replace(NavTarget.Room(roomIdOrAlias = roomIdOrAlias, serverNames = serverNames))
                    }

                    override fun navigateToRoomDirectory() {
                        backstack.push(NavTarget.RoomDirectory)
                    }
                }

                startChatEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    callback = callback,
                )
            }
            is NavTarget.CreateSpace -> {
                // PSST (R-2701): a community (space + announcements channel + community state), then its screen
                val callback = object : PsstCommunityCreateEntryPoint.Callback {
                    override fun onCommunityCreated(spaceId: RoomId) {
                        lifecycleScope.launch {
                            backstack.pop()
                            attachRoom(
                                roomIdOrAlias = spaceId.toRoomIdOrAlias(),
                                serverNames = emptyList(),
                                clearBackstack = false,
                            )
                        }
                    }

                    override fun onCancel() {
                        backstack.pop()
                    }
                }
                psstCommunityCreateEntryPoint.createNode(parentNode = this, buildContext = buildContext, callback = callback)
            }
            is NavTarget.SecureBackup -> {
                secureBackupEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = SecureBackupEntryPoint.Params(initialElement = navTarget.initialElement),
                    callback = object : SecureBackupEntryPoint.Callback {
                        override fun onDone() {
                            backstack.pop()
                        }
                    },
                )
            }
            NavTarget.Ftue -> {
                ftueEntryPoint.createNode(this, buildContext)
            }
            NavTarget.LinkNewDevice -> {
                val callback = object : LinkNewDeviceEntryPoint.Callback {
                    override fun onDone() {
                        backstack.pop()
                    }
                }
                linkNewDeviceEntryPoint.createNode(this, buildContext, callback)
            }
            NavTarget.RoomDirectory -> {
                roomDirectoryEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    callback = object : RoomDirectoryEntryPoint.Callback {
                        override fun navigateToRoom(roomDescription: RoomDescription) {
                            lifecycleScope.launch {
                                attachRoom(
                                    roomIdOrAlias = roomDescription.roomId.toRoomIdOrAlias(),
                                    roomDescription = roomDescription,
                                    trigger = JoinedRoomAnalyticsEvent.Trigger.RoomDirectory,
                                )
                            }
                        }
                    },
                )
            }
            NavTarget.LoRa -> loRaEntryPoint.createNode(this, buildContext)
            is NavTarget.PsstWalkie -> psstWalkieEntryPoint.createRoomNode(this, buildContext, navTarget.roomId, psstWalkieCallback())
            NavTarget.PsstWalkieCreate -> psstWalkieEntryPoint.createCreateNode(this, buildContext, psstWalkieCallback())
            is NavTarget.IncomingVerificationRequest -> {
                incomingVerificationEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = IncomingVerificationEntryPoint.Params(navTarget.data),
                    callback = object : IncomingVerificationEntryPoint.Callback {
                        override fun onDone() {
                            backstack.pop()
                            // PSST (D81): answered over the FTUE — let the FTUE continue if this session is verified now
                            ftueService.psstOnVerifiedByIncomingRequest()
                        }
                    },
                )
            }
        }
    }

    /**
     * Wait for the home screen to be attached, i.e. for the FTUE to be complete.
     */
    internal suspend fun waitForHome() {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
    }

    /** PSST (R-2701-UX, A3): where the walkie room screen and the create flow navigate. */
    private fun psstWalkieCallback() = object : PsstWalkieEntryPoint.Callback {
        override fun openWalkie(roomId: RoomId, replaceCurrent: Boolean) {
            if (replaceCurrent) backstack.replace(NavTarget.PsstWalkie(roomId)) else backstack.push(NavTarget.PsstWalkie(roomId))
        }

        override fun openChat(roomId: RoomId) {
            lifecycleScope.launch { attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias()) }
        }

        override fun openSettings(roomId: RoomId) {
            lifecycleScope.launch { attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.Details) }
        }

        override fun close() {
            backstack.pop()
        }
    }

    suspend fun attachRoom(
        roomIdOrAlias: RoomIdOrAlias,
        serverNames: List<String> = emptyList(),
        trigger: JoinedRoomAnalyticsEvent.Trigger? = null,
        roomDescription: RoomDescription? = null,
        initialElement: RoomNavigationTarget = RoomNavigationTarget.Root(),
        clearBackstack: Boolean = false,
    ): RoomFlowNode {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
        attachChild<RoomFlowNode> {
            val roomNavTarget = NavTarget.Room(
                roomIdOrAlias = roomIdOrAlias,
                serverNames = serverNames,
                roomDescription = roomDescription,
                trigger = trigger,
                initialElement = initialElement,
            )
            backstack.accept(AttachRoomOperation(roomNavTarget, clearBackstack))
        }

        // If we don't do this check, we might be returning while a previous node with the same type is still displayed
        // This means we may attach some new nodes to that one, which will be quickly replaced by the one instantiated above
        return waitForChildAttached<RoomFlowNode, NavTarget> {
            it is NavTarget.Room &&
                it.roomIdOrAlias == roomIdOrAlias &&
                it.initialElement == initialElement
        }
    }

    /**
     * PSST (A-PUSH): the walkie-talkie call notification — the walkie room screen of [roomId]; [connect]: connect at once
     * (it was connected when the app was killed). The app is in the foreground now, so the microphone service may start.
     */
    suspend fun attachPsstWalkie(roomId: RoomId, connect: Boolean) {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
        backstack.push(NavTarget.PsstWalkie(roomId))
        if (connect) {
            val roomName = matrixClient.getRoomInfo(roomId).getOrNull()?.let { it.name ?: it.rawName }.orEmpty()
            psstPttService.connect(roomId, roomName)
                .onFailure { Timber.w(it, "PSST: walkie-talkie not connected from the notification") }
        }
    }

    suspend fun attachUser(userId: UserId) {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
        attachChild<Node> {
            backstack.push(
                NavTarget.UserProfile(
                    userId = userId,
                )
            )
        }
    }

    @Composable
    override fun View(modifier: Modifier) {
        val colors by remember {
            enterpriseService.semanticColorsFlow(sessionId = matrixClient.sessionId)
        }.collectAsState(SemanticColorsLightDark.default)

        val mapTilerConfig by locationService.mapTilerConfig.collectAsState()

        ElementThemeApp(
            appPreferencesStore = appPreferencesStore,
            featureFlagService = featureFlagService,
            compoundLight = colors.light,
            compoundDark = colors.dark,
            buildMeta = buildMeta,
        ) {
            CompositionLocalProvider(LocalMapTilerConfig provides mapTilerConfig, LocalPsstWalkieUi provides psstWalkieUi) {
                val isOnline by syncService.isOnline.collectAsState()
                // Outside the connectivity indicator so the two strips stack rather than fight: an
                // offline banner during a call belongs under the call bar, not over it.
                nativeCallHost.Render(modifier = modifier) { callContentModifier ->
                    ConnectivityIndicatorContainer(
                        isOnline = isOnline,
                        modifier = callContentModifier,
                    ) { contentModifier ->
                        Box(modifier = contentModifier) {
                            val ftueState by ftueService.state.collectAsState()
                            BackstackView(transitionHandler = rememberLoggedInFlowTransitionHandler(backstack))
                            if (ftueState is FtueState.Complete) {
                                PermanentChild(permanentNavModel = permanentNavModel, navTarget = NavTarget.LoggedInPermanent)
                            }
                            // PSST (LORA-CORE): one-time notice after the switch from the earlier LoRa design
                            psstLoRaService.MigrationNotice()
                        }
                    }
                }
            }
        }
    }
}

@Parcelize
private class AttachRoomOperation(
    val roomTarget: LoggedInFlowNode.NavTarget.Room,
    val clearBackstack: Boolean,
) : BackStackOperation<LoggedInFlowNode.NavTarget> {
    /**
     * Returns a list containing last [count] elements that match [predicate] while preserving other elements.
     */
    private fun <T> List<T>.keepingLast(count: Int, predicate: (T) -> Boolean): List<T> {
        val matchingIndices = indices.filter { predicate(this[it]) }
        val indicesToRemove = matchingIndices.dropLast(count).toSet()
        return filterIndexed { index, _ -> index !in indicesToRemove }
    }

    override fun isApplicable(elements: NavElements<LoggedInFlowNode.NavTarget, BackStack.State>) = true

    override fun invoke(elements: BackStackElements<LoggedInFlowNode.NavTarget>): BackStackElements<LoggedInFlowNode.NavTarget> {
        return if (clearBackstack) {
            // Makes sure the room list target is alone in the backstack and stashed
            elements.mapNotNull { element ->
                if (element.key.navTarget == LoggedInFlowNode.NavTarget.Home) {
                    element.transitionTo(STASHED, this)
                } else {
                    null
                }
            } + BackStackElement(
                key = NavKey(roomTarget),
                fromState = CREATED,
                targetState = ACTIVE,
                operation = this
            )
        } else {
            val existingRoomElement = elements.find {
                val roomNavTarget = it.key.navTarget as? LoggedInFlowNode.NavTarget.Room
                roomNavTarget?.roomIdOrAlias == roomTarget.roomIdOrAlias
            }

            // Make sure the backstack of rooms can't grow indefinitely when opening permalinks.
            val roomElementCount = elements.count { it.key.navTarget is LoggedInFlowNode.NavTarget.Room }

            Timber.d("Current room nodes: $roomElementCount/$MAX_ROOM_NODE_COUNT")
            // Crate a new list keeping all the elements, but for Room ones just keep the last MAX_ROOM_NODE_COUNT
            val currentElements = elements.keepingLast(MAX_ROOM_NODE_COUNT) { element ->
                element.key.navTarget is LoggedInFlowNode.NavTarget.Room
            }

            // If the room already existed, remove it from the stack and add a new node at the end
            if (existingRoomElement != null) {
                currentElements.mapNotNull { element ->
                    if (element == existingRoomElement) {
                        null
                    } else {
                        element.transitionTo(STASHED, this)
                    }
                } + // Always create a new element, otherwise we wouldn't be navigating to the target event id or child node
                    BackStackElement(
                        key = NavKey(roomTarget),
                        fromState = CREATED,
                        targetState = ACTIVE,
                        operation = this
                    )
            } else {
                // Otherwise, just push the new node to the end of the backstack
                Push<LoggedInFlowNode.NavTarget>(roomTarget).invoke(currentElements)
            }
        }
    }
}
