/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.appnav.loggedin

import io.element.android.libraries.matrix.api.search.psst.PsstSearchIndexing
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Inject
import im.vector.app.features.analytics.plan.CryptoSessionStateChange
import im.vector.app.features.analytics.plan.UserProperties
import io.element.android.features.networkmonitor.api.NetworkMonitor
import io.element.android.features.networkmonitor.api.NetworkStatus
import io.element.android.libraries.architecture.AsyncData
import io.element.android.features.psstcommunity.api.PsstCommunityService
import io.element.android.features.psstptt.api.PsstPttService
import io.element.android.features.psstl2a.api.PsstWelcomeService
import io.element.android.features.psstl2b.api.PsstL2bService
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.core.log.logger.LoggerTag
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.encryption.EncryptionService
import io.element.android.libraries.matrix.api.encryption.RecoveryState
import io.element.android.libraries.matrix.api.roomlist.RoomListService
import io.element.android.libraries.matrix.api.sync.SyncService
import io.element.android.libraries.matrix.api.verification.SessionVerificationService
import io.element.android.libraries.matrix.api.verification.SessionVerifiedStatus
import io.element.android.libraries.permissions.api.PermissionsEvent
import io.element.android.libraries.permissions.api.PermissionsPresenter
import io.element.android.libraries.permissions.api.localnetwork.LocalNetworkPermissionAdvisor
import io.element.android.libraries.permissions.api.localnetwork.LocalNetworkPermissionDialog
import io.element.android.libraries.push.api.PushService
import io.element.android.libraries.push.api.PusherRegistrationFailure
import io.element.android.services.analytics.api.AnalyticsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import timber.log.Timber

private val pusherTag = LoggerTag("Pusher", LoggerTag.PushLoggerTag)

@Inject
class LoggedInPresenter(
    private val matrixClient: MatrixClient,
    private val syncService: SyncService,
    private val pushService: PushService,
    private val sessionVerificationService: SessionVerificationService,
    private val analyticsService: AnalyticsService,
    private val encryptionService: EncryptionService,
    private val networkMonitor: NetworkMonitor,
    private val localNetworkPermissionAdvisor: LocalNetworkPermissionAdvisor,
    permissionsPresenterFactory: PermissionsPresenter.Factory,
    private val psstSearchIndexing: PsstSearchIndexing,
    // PSST (R-2612): custom names sync, cleared-history index, scheduled messages
    private val psstL2bService: PsstL2bService,
    // PSST (R-2701): welcome messages (show/re-post) and joining the announcements channel of communities
    private val psstWelcomeService: PsstWelcomeService,
    private val psstCommunityService: PsstCommunityService,
    // PSST (R-2701, F): checks which rooms are walkie-talkie (PTT) rooms, so the lists hide them
    private val psstPttService: PsstPttService,
) : Presenter<LoggedInState> {
    private val localNetworkPermissionsPresenter: PermissionsPresenter =
        permissionsPresenterFactory.create(Manifest.permission.ACCESS_LOCAL_NETWORK)

    @Composable
    override fun present(): LoggedInState {
        val coroutineScope = rememberCoroutineScope()
        val ignoreRegistrationError by remember {
            pushService.ignoreRegistrationError(matrixClient.sessionId)
        }.collectAsState(initial = false)
        val pusherRegistrationState = remember<MutableState<AsyncData<Unit>>> { mutableStateOf(AsyncData.Uninitialized) }
        LaunchedEffect(Unit) { preloadAccountManagementUrl() }
        // PSST (D80): index the message history for search while psst is on screen
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { psstSearchIndexing.runWhileVisible() }
        }
        // PSST (R-2612): the L2 features' background work of this session while psst is on screen
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { psstL2bService.runWhileVisible() }
        }
        // PSST (R-2701)
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { psstWelcomeService.runWhileVisible() }
        }
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { psstCommunityService.runWhileVisible() }
        }
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { psstPttService.runWhileVisible() }
        }
        LaunchedEffect(Unit) {
            sessionVerificationService.sessionVerifiedStatus
                .onEach { sessionVerifiedStatus ->
                    when (sessionVerifiedStatus) {
                        SessionVerifiedStatus.Unknown -> Unit
                        SessionVerifiedStatus.Verified -> {
                            Timber.tag(pusherTag.value).d("Ensure pusher is registered")
                            pushService.ensurePusherIsRegistered(matrixClient).fold(
                                onSuccess = {
                                    Timber.tag(pusherTag.value).d("Pusher registered")
                                    pusherRegistrationState.value = AsyncData.Success(Unit)
                                },
                                onFailure = {
                                    Timber.tag(pusherTag.value).e(it, "Failed to register pusher")
                                    pusherRegistrationState.value = AsyncData.Failure(it)
                                },
                            )
                        }
                        SessionVerifiedStatus.NotVerified -> {
                            pusherRegistrationState.value = AsyncData.Failure(PusherRegistrationFailure.AccountNotVerified())
                        }
                    }
                }
                .launchIn(this)
        }
        val syncIndicator by matrixClient.roomListService.syncIndicator.collectAsState()
        val isOnline by syncService.isOnline.collectAsState()
        val hasNetwork by networkMonitor.connectivity.collectAsState()
        val syncIndicatorState by remember {
            derivedStateOf {
                when {
                    isOnline -> if (syncIndicator == RoomListService.SyncIndicator.Show) {
                        SyncIndicatorState.Syncing
                    } else {
                        SyncIndicatorState.Hidden
                    }
                    hasNetwork == NetworkStatus.Connected -> SyncIndicatorState.ServerUnreachable
                    else -> SyncIndicatorState.Hidden
                }
            }
        }
        LaunchedEffect(Unit) {
            combine(
                sessionVerificationService.sessionVerifiedStatus,
                encryptionService.recoveryStateStateFlow
            ) { verificationState, recoveryState ->
                reportCryptoStatusToAnalytics(verificationState, recoveryState)
            }.launchIn(this)
        }

        LaunchedEffect(Unit) {
            // Keep automatic call status (m.call) in sync with homeserver support.
            val enabled = matrixClient.isUserStatusSupported().getOrDefault(false)
            matrixClient.enableAutomaticCallStatus(enabled)
        }

        val networkConnectivity by networkMonitor.connectivity.collectAsState()
        LaunchedEffect(networkConnectivity) {
            if (networkConnectivity == NetworkStatus.Connected) {
                // Refresh homeserver capabilities when the network is back
                matrixClient.homeserverCapabilities().refresh()
            }
        }

        val localNetworkPermissionState = localNetworkPermissionsPresenter.present()
        var localNetworkPromptDismissedThisSession by remember { mutableStateOf(false) }
        val advisorRequestsPrompt by produceState(initialValue = false, localNetworkPermissionState.permissionGranted) {
            value = localNetworkPermissionAdvisor.shouldRequestPermissionFor(matrixClient.homeserverUrl)
        }
        LaunchedEffect(localNetworkPermissionState.permissionGranted) {
            if (localNetworkPermissionState.permissionGranted) localNetworkPromptDismissedThisSession = false
        }
        val localNetworkPermissionDialog = when {
            !advisorRequestsPrompt -> LocalNetworkPermissionDialog.None
            localNetworkPromptDismissedThisSession -> LocalNetworkPermissionDialog.None
            localNetworkPermissionState.shouldShowRationale -> LocalNetworkPermissionDialog.Rationale
            else -> LocalNetworkPermissionDialog.Settings
        }

        fun handleEvent(event: LoggedInEvent) {
            when (event) {
                is LoggedInEvent.CloseErrorDialog -> {
                    pusherRegistrationState.value = AsyncData.Uninitialized
                    if (event.doNotShowAgain) {
                        coroutineScope.launch {
                            pushService.setIgnoreRegistrationError(matrixClient.sessionId, true)
                        }
                    }
                }
                LoggedInEvent.DismissLocalNetworkPermissionPrompt -> {
                    localNetworkPromptDismissedThisSession = true
                }
                LoggedInEvent.RequestLocationNetworkPermission -> {
                    if (localNetworkPermissionDialog == LocalNetworkPermissionDialog.Settings) {
                        localNetworkPermissionState.eventSink(PermissionsEvent.OpenSystemSettingAndCloseDialog)
                    } else {
                        localNetworkPermissionState.eventSink(PermissionsEvent.RequestPermissions)
                    }
                    localNetworkPromptDismissedThisSession = true
                }
            }
        }

        return LoggedInState(
            syncIndicatorState = syncIndicatorState,
            pusherRegistrationState = pusherRegistrationState.value,
            ignoreRegistrationError = ignoreRegistrationError,
            localNetworkPermissionDialog = localNetworkPermissionDialog,
            eventSink = ::handleEvent,
        )
    }

    private fun reportCryptoStatusToAnalytics(verificationState: SessionVerifiedStatus, recoveryState: RecoveryState) {
        // Update first the user property, to store the current status for that posthog user
        val userVerificationState = verificationState.toAnalyticsUserPropertyValue()
        val userRecoveryState = recoveryState.toAnalyticsUserPropertyValue()
        if (userRecoveryState != null && userVerificationState != null) {
            // we want to report when both value are known (if one is unknown we wait until we have them both)
            analyticsService.updateUserProperties(
                UserProperties(
                    verificationState = userVerificationState,
                    recoveryState = userRecoveryState
                )
            )
        }

        // Also report when there is a change in the state, to be able to track the changes
        val changeVerificationState = verificationState.toAnalyticsStateChangeValue()
        val changeRecoveryState = recoveryState.toAnalyticsStateChangeValue()
        if (changeVerificationState != null && changeRecoveryState != null) {
            analyticsService.capture(CryptoSessionStateChange(changeRecoveryState, changeVerificationState))
        }
    }

    private fun CoroutineScope.preloadAccountManagementUrl() = launch {
        matrixClient.getAccountManagementUrl(null)
    }
}
