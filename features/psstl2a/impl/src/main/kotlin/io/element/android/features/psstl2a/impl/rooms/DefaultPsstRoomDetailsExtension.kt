/*
 * PSST (R-2612, L2-02, L2-04, L2-12): room details sections — channel info (invite link, discussion group), "Show
 * topics as tabs" (admins) and "No forwarding or saving" (admins, with the truthful explanation).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.rooms

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import dev.zacsweers.metro.ContributesBinding
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstl2a.api.PsstNoForwardService
import io.element.android.features.psstl2a.api.PsstRoomDetailsExtension
import io.element.android.features.psstl2a.api.PsstWelcomeEditorDialog
import io.element.android.features.psstl2a.api.PsstWelcomeService
import io.element.android.features.psstl2a.api.R
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.RoomNotificationMode
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.StateEventType
import io.element.android.libraries.matrix.api.room.powerlevels.permissionsAsState
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstChannelState
import io.element.android.libraries.psstl2a.PsstOrganizeEventType
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import io.element.android.libraries.psstl2a.PsstRoomsText
import io.element.android.libraries.psstl2a.PsstTopicsState
import io.element.android.libraries.psstl2a.PsstWelcomeEventType
import kotlinx.coroutines.launch

@ContributesBinding(RoomScope::class)
class DefaultPsstRoomDetailsExtension(
    private val room: JoinedRoom,
    private val service: PsstL2aMatrixService,
    private val noForward: PsstNoForwardService,
    // PSST (R-2701, B1, B2)
    private val matrixClient: MatrixClient,
    private val welcomeService: PsstWelcomeService,
) : PsstRoomDetailsExtension {
    @Composable
    override fun Sections(openRoom: (RoomId) -> Unit) {
        val scope = rememberCoroutineScope()
        val info by room.roomInfoFlow.collectAsState()
        val channelJson by remember { service.stateContentFlow(room.roomId, PsstRoomsEventType.CHANNEL) }
            .collectAsState(service.cachedStateContent(room.roomId, PsstRoomsEventType.CHANNEL))
        val discussionJson by remember { service.stateContentFlow(room.roomId, PsstRoomsEventType.CHANNEL_DISCUSSION) }
            .collectAsState(service.cachedStateContent(room.roomId, PsstRoomsEventType.CHANNEL_DISCUSSION))
        val topicsJson by remember { service.stateContentFlow(room.roomId, PsstRoomsEventType.TOPICS) }
            .collectAsState(service.cachedStateContent(room.roomId, PsstRoomsEventType.TOPICS))
        val noForwardOn by remember { noForward.isEnabledFlow(room.roomId) }.collectAsState(noForward.isEnabled(room.roomId))
        val canTopics by room.permissionsAsState(false) { it.canOwnUserSendState(StateEventType.Custom(PsstRoomsEventType.TOPICS)) }
        val canNoForward by room.permissionsAsState(false) { it.canOwnUserSendState(StateEventType.Custom(PsstOrganizeEventType.NO_FORWARD)) }
        var isSaving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<Int?>(null) }
        var copied by remember { mutableStateOf(false) }
        val clipboard = LocalClipboardManager.current
        val context = LocalContext.current

        fun run(failure: Int, block: suspend () -> Result<Unit>) {
            if (isSaving) return
            isSaving = true
            scope.launch {
                block().onFailure { error = failure }
                isSaving = false
            }
        }

        val channel = PsstChannelState.fromJson(channelJson)
        if (channel != null) {
            val server = PsstRoomsText.serverName(room.sessionId.value) ?: "psst.pro"
            val link = info.canonicalAlias?.value?.let { PsstPermalinks.roomAlias(it) } ?: PsstPermalinks.roomId(room.roomId.value, listOf(server))
            PreferenceCategory(title = stringResource(R.string.psst_channel_info_header)) {
                // PSST (R-2701, B2): subscriber count, mute, channel link
                val subscribers = info.joinedMembersCount.toInt()
                ListItem(
                    leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.UserProfile())),
                    content = { Text(pluralStringResource(R.plurals.psst_channel_subscribers, subscribers, subscribers)) },
                )
                val isMuted = info.userDefinedNotificationMode == RoomNotificationMode.MUTE
                ListItem(
                    leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.NotificationsOff())),
                    content = { Text(stringResource(R.string.psst_channel_mute)) },
                    supportingContent = { Text(stringResource(R.string.psst_channel_mute_footer)) },
                    trailingContent = ListItemContent.Switch(checked = isMuted, enabled = !isSaving),
                    onClick = {
                        run(R.string.psst_channel_mute_failed) {
                            val notifications = matrixClient.notificationSettingsService
                            if (isMuted) {
                                notifications.unmuteRoom(room.roomId, isEncrypted = info.isEncrypted == true, isOneToOne = false)
                            } else {
                                notifications.muteRoom(room.roomId)
                            }
                        }
                    },
                )
                ListItem(
                    leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Link())),
                    content = { Text(stringResource(R.string.psst_channel_link)) },
                    supportingContent = { Text(if (copied) stringResource(R.string.psst_channel_info_copied) else link) },
                    onClick = {
                        clipboard.setText(AnnotatedString(link))
                        copied = true
                    },
                )
                ListItem(
                    leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.ShareAndroid())),
                    content = { Text(stringResource(R.string.psst_channel_info_share)) },
                    onClick = {
                        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                        context.startActivity(Intent.createChooser(intent, null))
                    },
                )
                channel.discussionRoomID?.let { id ->
                    ListItem(
                        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Threads())),
                        content = { Text(stringResource(R.string.psst_channel_info_discussion)) },
                        onClick = { openRoom(RoomId(id)) },
                    )
                }
            }
        } else if (discussionJson == null && !info.isDm) {
            val topics = PsstTopicsState.fromJson(topicsJson)
            PreferenceCategory(title = stringResource(R.string.psst_topics_title)) {
                ListItem(
                    leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Threads())),
                    content = { Text(stringResource(R.string.psst_topics_settings_toggle)) },
                    supportingContent = { Text(stringResource(R.string.psst_topics_settings_footer)) },
                    trailingContent = ListItemContent.Switch(checked = topics.enabled, enabled = canTopics && !isSaving),
                    enabled = canTopics && !isSaving,
                    onClick = if (canTopics) {
                        {
                            run(
                            R.string.psst_topics_failed
                        ) { service.sendState(room.roomId, PsstRoomsEventType.TOPICS, topics.copy(enabled = !topics.enabled).json) }
                        }
                    } else {
                        null
                    },
                )
            }
        }
        // PSST (R-2701, B1): welcome message of a group or channel (not in DMs and discussion rooms)
        if (discussionJson == null && !info.isDm) {
            WelcomeSection()
        }
        PreferenceCategory {
            ListItem(
                leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Block())),
                content = { Text(stringResource(R.string.psst_nf_title)) },
                supportingContent = {
                    Text(
                        stringResource(R.string.psst_nf_explanation) +
                            if (canNoForward) "" else "\n" + stringResource(R.string.psst_nf_admins_only)
                    )
                },
                trailingContent = ListItemContent.Switch(checked = noForwardOn, enabled = canNoForward && !isSaving),
                enabled = canNoForward && !isSaving,
                onClick = if (canNoForward) {
                    { run(R.string.psst_nf_failed) { noForward.setEnabled(room.roomId, !noForwardOn) } }
                } else {
                    null
                },
            )
        }
        error?.let { ErrorDialog(content = stringResource(it), onSubmit = { error = null }) }
    }

    @Composable
    private fun WelcomeSection() {
        val scope = rememberCoroutineScope()
        val state by remember { welcomeService.stateFlow(room.roomId) }.collectAsState(null)
        val canSet by room.permissionsAsState(false) { it.canOwnUserSendState(StateEventType.Custom(PsstWelcomeEventType.WELCOME)) }
        var editing by remember { mutableStateOf(false) }
        var isSaving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val isOn = state?.enabled == true
        if (!canSet && !isOn) return
        PreferenceCategory {
            ListItem(
                leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Chat())),
                content = { Text(stringResource(R.string.psst_welcome_title)) },
                supportingContent = { Text(stringResource(if (isOn) R.string.psst_welcome_settings_on else R.string.psst_welcome_settings_off)) },
                enabled = canSet,
                onClick = if (canSet) {
                    { editing = true }
                } else {
                    null
                },
            )
        }
        if (editing) {
            PsstWelcomeEditorDialog(
                initialText = welcomeService.knownText(room.roomId).orEmpty(),
                isEnabled = isOn,
                isSaving = isSaving,
                onSave = { text ->
                    isSaving = true
                    scope.launch {
                        welcomeService.setWelcome(room.roomId, text)
                            .onSuccess { editing = false }
                            .onFailure { failed = true }
                        isSaving = false
                    }
                },
                onDismiss = { editing = false },
            )
        }
        if (failed) ErrorDialog(content = stringResource(R.string.psst_welcome_failed), onSubmit = { failed = false })
    }
}
