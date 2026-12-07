/*
 * PSST (R-2701, F): the walkie-talkie in a group or channel — the „Vysielačka“ bar under the top bar of the messages
 * screen (join with one tap, hold to talk, „Vysielate“ / „Hovorí <meno>“, disconnect) and the admin toggle in the room
 * details (PL ≥ 50: whoever may send the eu.macet.psst.ptt state).
 * PSST (R-2701-UX, A5): the bar shows only while this device is connected here (the walkie room screen is the main
 * place now); the header icon opens the walkie room screen, or for admins the enable dialog; the toggle sits in the
 * „Hlas a video“ section of the room details.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.zacsweers.metro.ContributesBinding
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstptt.api.PsstPttConnectError
import io.element.android.features.psstptt.api.PsstPttConnectException
import io.element.android.features.psstptt.api.PsstPttRoomExtension
import io.element.android.features.psstptt.api.PsstPttService
import io.element.android.features.psstptt.api.PsstPttSessionManager
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.features.psstptt.api.PsstPttSessionState.Connection
import io.element.android.features.psstptt.api.PsstPttSessionState.Floor
import io.element.android.features.psstptt.api.PsstPttSessionState.SendFailure
import io.element.android.features.psstptt.api.PsstWalkieUi
import io.element.android.features.psstptt.api.R
import io.element.android.libraries.designsystem.components.dialogs.ConfirmationDialog
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.StateEventType
import io.element.android.libraries.matrix.api.room.powerlevels.permissionsAsState
import io.element.android.libraries.psstptt.PsstPttEventType
import kotlinx.coroutines.launch

@ContributesBinding(RoomScope::class)
class DefaultPsstPttRoomExtension(
    private val room: JoinedRoom,
    private val service: PsstPttService,
    private val sessionManager: PsstPttSessionManager,
    private val walkieUi: PsstWalkieUi,
) : PsstPttRoomExtension {
    @Composable
    override fun Bar(modifier: Modifier) {
        val info by room.roomInfoFlow.collectAsState()
        if (info.isDm || info.isSpace) return
        val pttState by remember { service.stateFlow(room.roomId) }.collectAsState(null)
        val session by sessionManager.state.collectAsState()
        val here = session?.takeIf { it.parentRoomId == room.roomId }
        // PSST (R-2701-UX): only while connected here; joining goes through the header icon and the walkie room screen.
        if (here == null) return

        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        var error by remember { mutableStateOf<Int?>(null) }
        val roomName = info.name ?: info.rawName.orEmpty()

        fun connect() {
            scope.launch {
                service.connect(room.roomId, roomName).onFailure {
                    error = when ((it as? PsstPttConnectException)?.error) {
                        PsstPttConnectError.NO_MICROPHONE_PERMISSION -> R.string.psst_ptt_mic_needed
                        PsstPttConnectError.IN_CALL -> R.string.psst_ptt_in_call
                        else -> R.string.psst_ptt_failed
                    }
                }
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) connect() else error = R.string.psst_ptt_mic_needed
        }

        Row(
            modifier = modifier
                .fillMaxWidth()
                .background(ElementTheme.colors.bgSubtleSecondary)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = CompoundIcons.MicOn(),
                contentDescription = null,
                tint = if (here?.isTransmitting == true) ElementTheme.colors.iconAccentPrimary else ElementTheme.colors.iconSecondary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = stringResource(R.string.psst_ptt_title), style = ElementTheme.typography.fontBodyMdMedium)
                Text(
                    text = statusText(here),
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = ElementTheme.colors.textSecondary,
                )
            }
            if (here == null) {
                Button(
                    text = stringResource(R.string.psst_ptt_join),
                    size = ButtonSize.Small,
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            connect()
                        } else {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )
            } else {
                TalkButton(session = here)
                TextButton(text = stringResource(R.string.psst_ptt_leave), size = ButtonSize.Small, onClick = sessionManager::disconnect)
            }
        }
        error?.let { message ->
            ErrorDialog(content = stringResource(message), onSubmit = { error = null })
        }
        here.sendFailure?.let { failure ->
            ErrorDialog(content = stringResource(failure.messageRes()), onSubmit = sessionManager::dismissSendFailure)
        }
    }

    @Composable
    private fun statusText(session: PsstPttSessionState?): String = when {
        session == null -> stringResource(R.string.psst_ptt_tap_to_join)
        session.connection == Connection.JOINING -> stringResource(R.string.psst_ptt_joining)
        session.connection == Connection.CONNECTING -> stringResource(R.string.psst_ptt_connecting)
        session.connection == Connection.FAILED -> stringResource(R.string.psst_ptt_failed)
        else -> when (val floor = session.floor) {
            is Floor.Transmitting -> if (floor.secondsLeft <= 10) {
                stringResource(R.string.psst_ptt_transmitting_seconds, floor.secondsLeft)
            } else {
                stringResource(R.string.psst_ptt_transmitting)
            }
            is Floor.Busy -> stringResource(R.string.psst_ptt_speaking, floor.name)
            is Floor.Receiving -> stringResource(R.string.psst_ptt_speaking, floor.name)
            Floor.Idle -> stringResource(R.string.psst_ptt_connected)
        }
    }

    /** Press and hold: down takes the floor (or plays busy), up releases it. */
    @Composable
    private fun TalkButton(session: PsstPttSessionState) {
        val enabled = session.connection == Connection.CONNECTED
        val manager by rememberUpdatedState(sessionManager)
        val label = stringResource(R.string.psst_ptt_hold_to_talk)
        val color = when {
            !enabled -> ElementTheme.colors.bgActionPrimaryDisabled
            session.isTransmitting -> ElementTheme.colors.bgCriticalPrimary
            else -> ElementTheme.colors.bgActionPrimaryRest
        }
        Box(
            modifier = Modifier
                .size(width = 96.dp, height = 40.dp)
                .background(color, RoundedCornerShape(20.dp))
                .semantics {
                    role = Role.Button
                    contentDescription = label
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(
                        onPress = {
                            manager.press()
                            try {
                                tryAwaitRelease()
                            } finally {
                                manager.release()
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.psst_ptt_talk),
                style = ElementTheme.typography.fontBodyMdMedium,
                color = ElementTheme.colors.textOnSolidPrimary,
            )
        }
    }

    @Composable
    override fun Settings() {
        val info by room.roomInfoFlow.collectAsState()
        if (info.isDm || info.isSpace) return
        val canChange by room.permissionsAsState(false) { it.canOwnUserSendState(StateEventType.Custom(PsstPttEventType.PTT)) }
        if (!canChange) return
        val pttState by remember { service.stateFlow(room.roomId) }.collectAsState(null)
        val scope = rememberCoroutineScope()
        var isSaving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val enabled = pttState?.enabled == true
        // PSST (R-2701-UX, A5): the voice / call section of the room settings (never under security).
        PreferenceCategory(title = stringResource(R.string.psst_walkie_voice_section)) {
            ListItem(
                leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.MicOn())),
                content = { Text(stringResource(R.string.psst_ptt_settings_toggle)) },
                supportingContent = { Text(stringResource(R.string.psst_ptt_settings_footer)) },
                trailingContent = ListItemContent.Switch(checked = enabled, enabled = !isSaving),
                enabled = !isSaving,
                onClick = {
                    if (isSaving) return@ListItem
                    isSaving = true
                    scope.launch {
                        service.setEnabled(room.roomId, !enabled).onFailure { failed = true }
                        isSaving = false
                    }
                },
            )
        }
        if (failed) {
            ErrorDialog(content = stringResource(R.string.psst_ptt_settings_failed), onSubmit = { failed = false })
        }
    }

    @Composable
    override fun HeaderAction() {
        val info by room.roomInfoFlow.collectAsState()
        if (info.isSpace) return
        val pttState by remember { service.stateFlow(room.roomId) }.collectAsState(null)
        val canChange by room.permissionsAsState(false) { it.canOwnUserSendState(StateEventType.Custom(PsstPttEventType.PTT)) }
        val enabled = pttState?.isUsable == true
        // DMs: only while it is on (the profile button is the entry); others: on, or off for admins.
        if (!enabled && (info.isDm || !canChange)) return
        var showEnable by remember { mutableStateOf(false) }
        var isSaving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val label = stringResource(R.string.psst_walkie_tab)
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_psst_walkie),
            contentDescription = label,
            tint = if (enabled) ElementTheme.colors.iconPrimary else ElementTheme.colors.iconSecondary,
            modifier = Modifier
                .clickable(onClickLabel = label) { if (enabled) walkieUi.open(room.roomId) else showEnable = true }
                .padding(4.dp),
        )
        Spacer(Modifier.width(8.dp))
        if (showEnable) {
            ConfirmationDialog(
                title = stringResource(R.string.psst_walkie_tab),
                content = stringResource(R.string.psst_walkie_enable_sheet),
                submitText = stringResource(R.string.psst_walkie_turn_on),
                onSubmitClick = {
                    if (isSaving) return@ConfirmationDialog
                    isSaving = true
                    scope.launch {
                        service.setEnabled(room.roomId, true)
                            .onSuccess {
                                showEnable = false
                                walkieUi.open(room.roomId)
                            }
                            .onFailure { failed = true }
                        isSaving = false
                    }
                },
                onDismiss = { showEnable = false },
            )
        }
        if (failed) {
            ErrorDialog(content = stringResource(R.string.psst_ptt_settings_failed), onSubmit = { failed = false })
        }
    }
}

/** PSST (R-2701-UX QA, Q4): the message of a take that could not be sent. */
internal fun SendFailure.messageRes(): Int = when (this) {
    SendFailure.OWN_UNSIGNED_DEVICE -> R.string.psst_ptt_send_failed_own_unsigned_device
    SendFailure.MEMBER_UNSIGNED_DEVICE -> R.string.psst_ptt_send_failed_member_unsigned_device
    SendFailure.OTHER -> R.string.psst_ptt_send_failed
}
