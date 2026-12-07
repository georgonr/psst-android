/*
 * PSST (R-2701, A): the psst sections of the community screen — invite link (copy / share), admins and members (add /
 * remove admin, remove from community), welcome message (stored in the announcements channel), new channel.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstcommunity.impl

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.zacsweers.metro.ContributesBinding
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.psstcommunity.api.PsstCommunityActionResult
import io.element.android.features.psstcommunity.api.PsstCommunityCallbacks
import io.element.android.features.psstcommunity.api.PsstCommunityService
import io.element.android.features.psstcommunity.api.PsstCommunitySpaceExtension
import io.element.android.features.psstcommunity.api.R
import io.element.android.features.psstl2a.api.PsstWelcomeEditorDialog
import io.element.android.features.psstl2a.api.PsstWelcomeService
import io.element.android.libraries.designsystem.components.dialogs.ConfirmationDialog
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.theme.components.DropdownMenu
import io.element.android.libraries.designsystem.theme.components.DropdownMenuItem
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Surface
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.RoomMember
import io.element.android.libraries.matrix.api.room.RoomMembersState
import io.element.android.libraries.matrix.api.room.RoomMembershipState
import io.element.android.libraries.psstcommunity.PsstCommunitySpecs
import io.element.android.libraries.psstcommunity.psstViaFor
import io.element.android.libraries.ui.strings.CommonStrings
import io.element.android.services.toolbox.api.strings.StringProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.jvm.optionals.getOrNull

@ContributesBinding(RoomScope::class)
class DefaultPsstCommunitySpaceExtension(
    private val room: JoinedRoom,
    private val matrixClient: MatrixClient,
    private val communityService: PsstCommunityService,
    private val welcomeService: PsstWelcomeService,
    private val stringProvider: StringProvider,
) : PsstCommunitySpaceExtension {
    private val ownUserId get() = matrixClient.sessionId

    @Composable
    override fun Header(callbacks: PsstCommunityCallbacks, modifier: Modifier) {
        val info by room.roomInfoFlow.collectAsState()
        val announcements by remember { communityService.announcementsFlow(room.roomId) }.collectAsState(null)
        val isAdmin = (info.privilegedCreatorRole && ownUserId in info.creators) ||
            (info.roomPowerLevels?.powerLevelOf(ownUserId) ?: 0) >= PsstCommunitySpecs.ADMIN_LEVEL
        val link = PsstPermalinks.community(info.canonicalAlias?.value ?: room.roomId.value, psstViaFor(ownUserId.value))
        val clipboard = LocalClipboardManager.current
        val context = LocalContext.current
        var copied by remember { mutableStateOf(false) }
        var showAdmins by remember { mutableStateOf(false) }
        var showWelcome by remember { mutableStateOf(false) }
        // PSST (R-2701-UX, B2): the actions wrap instead of scrolling sideways (the last ones were cut off at the edge)
        FlowRow(
            modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            TextButton(
                text = "🔗 " + stringResource(if (copied) R.string.psst_community_link_copied else R.string.psst_community_link),
                onClick = {
                    clipboard.setText(AnnotatedString(link))
                    copied = true
                },
            )
            TextButton(
                text = stringResource(R.string.psst_community_share),
                onClick = {
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                    context.startActivity(Intent.createChooser(intent, null))
                },
            )
            TextButton(text = "👥 " + stringResource(R.string.psst_community_admins), onClick = { showAdmins = true })
            if (isAdmin) {
                if (announcements != null) TextButton(text = "👋 " + stringResource(R.string.psst_community_welcome), onClick = { showWelcome = true })
                TextButton(text = "📣 " + stringResource(R.string.psst_community_new_channel), onClick = callbacks::createChannel)
            }
        }
        if (showAdmins) AdminsDialog(isAdmin = isAdmin, onDismiss = { showAdmins = false })
        val announcementsId = announcements
        if (showWelcome && announcementsId != null) WelcomeEditor(announcementsId, onDismiss = { showWelcome = false })
    }

    @Composable
    private fun WelcomeEditor(announcementsId: RoomId, onDismiss: () -> Unit) {
        val scope = rememberCoroutineScope()
        val state by remember { welcomeService.stateFlow(announcementsId) }.collectAsState(null)
        var isSaving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        PsstWelcomeEditorDialog(
            initialText = welcomeService.knownText(announcementsId).orEmpty(),
            isEnabled = state?.enabled == true,
            isSaving = isSaving,
            onSave = { text ->
                isSaving = true
                scope.launch {
                    welcomeService.setWelcome(announcementsId, text).onSuccess { onDismiss() }.onFailure { failed = true }
                    isSaving = false
                }
            },
            onDismiss = onDismiss,
        )
        if (failed) ErrorDialog(content = stringResource(R.string.psst_community_action_failed), onSubmit = { failed = false })
    }

    @Composable
    private fun AdminsDialog(isAdmin: Boolean, onDismiss: () -> Unit) {
        val scope = rememberCoroutineScope()
        val membersState by room.membersStateFlow.collectAsState()
        var admins by remember { mutableStateOf<Set<String>>(emptySet()) }
        var isWorking by remember { mutableStateOf(false) }
        var menuFor by remember { mutableStateOf<UserId?>(null) }
        var confirmRemove by remember { mutableStateOf<RoomMember?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        suspend fun reloadAdmins() {
            communityService.admins(room.roomId).onSuccess { admins = it.toSet() }
        }
        LaunchedEffect(Unit) {
            room.updateMembers()
            reloadAdmins()
        }
        suspend fun report(result: Result<PsstCommunityActionResult>) {
            result.onSuccess { outcome ->
                if (outcome.failedRooms.isNotEmpty()) {
                    val names = outcome.failedRooms.map { id ->
                        matrixClient.getRoomInfoFlow(id).first().getOrNull()?.name ?: id.value
                    }
                    message = stringProvider.getString(R.string.psst_community_partial_failure, names.joinToString(", "))
                }
            }.onFailure { message = stringProvider.getString(R.string.psst_community_action_failed) }
            reloadAdmins()
            room.updateMembers()
        }
        fun run(block: suspend () -> Result<PsstCommunityActionResult>) {
            if (isWorking) return
            isWorking = true
            scope.launch {
                report(block())
                isWorking = false
            }
        }
        val members = (membersState as? RoomMembersState.Ready)?.roomMembers.orEmpty()
            .filter { it.membership == RoomMembershipState.JOIN || it.membership == RoomMembershipState.INVITE || it.membership == RoomMembershipState.KNOCK }
            .sortedWith(compareByDescending<RoomMember> { it.userId.value in admins }.thenBy { (it.displayName ?: it.userId.value).lowercase() })
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(modifier = Modifier.fillMaxSize(), color = ElementTheme.colors.bgCanvasDefault) {
                Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        TextButton(text = stringResource(CommonStrings.action_close), onClick = onDismiss)
                        Text(
                            text = stringResource(R.string.psst_community_admins_title),
                            style = ElementTheme.typography.fontHeadingSmMedium,
                            color = ElementTheme.colors.textPrimary,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Footer(stringResource(R.string.psst_community_admins_footer))
                        for (member in members) {
                            val isMemberAdmin = member.userId.value in admins
                            Box {
                                ListItem(
                                    content = { Text(member.displayName ?: member.userId.value) },
                                    supportingContent = {
                                        Text(
                                            listOfNotNull(
                                                member.userId.value,
                                                stringResource(R.string.psst_community_admin_badge).takeIf { isMemberAdmin },
                                            ).joinToString(" · ")
                                        )
                                    },
                                    onClick = if (isAdmin && member.userId != ownUserId) {
                                        { menuFor = member.userId }
                                    } else {
                                        null
                                    },
                                )
                                DropdownMenu(expanded = menuFor == member.userId, onDismissRequest = { menuFor = null }) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(stringResource(if (isMemberAdmin) R.string.psst_community_remove_admin else R.string.psst_community_make_admin))
                                        },
                                        onClick = {
                                            menuFor = null
                                            run { communityService.setAdmin(room.roomId, member.userId.value, !isMemberAdmin) }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.psst_community_remove_member), color = ElementTheme.colors.textCriticalPrimary) },
                                        onClick = {
                                            menuFor = null
                                            confirmRemove = member
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        confirmRemove?.let { member ->
            ConfirmationDialog(
                content = stringResource(R.string.psst_community_remove_confirm, member.displayName ?: member.userId.value),
                submitText = stringResource(R.string.psst_community_remove_member),
                destructiveSubmit = true,
                onSubmitClick = {
                    confirmRemove = null
                    run {
                        communityService.removeFromCommunity(room.roomId, member.userId.value, stringProvider.getString(R.string.psst_community_remove_reason))
                    }
                },
                onDismiss = { confirmRemove = null },
            )
        }
        message?.let { ErrorDialog(content = it, onSubmit = { message = null }) }
    }
}
