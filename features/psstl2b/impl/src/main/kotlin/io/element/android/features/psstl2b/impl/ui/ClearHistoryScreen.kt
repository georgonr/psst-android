/*
 * PSST (R-2612, L2-18): "Clear history" without leaving the chat — "Only for me" (room account data marker, all own
 * devices) or "For everyone" (redactions with the same planning, permissions, batching and 429 handling as iOS). The
 * dialog states truthfully what happens, including the levels when the other side's messages may not be deleted, what
 * the app can't delete locally, and that "Leave" is a separate action.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.DefaultPsstL2bService
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstl2b.history.HistoryRedactionProgress
import io.element.android.libraries.psstl2b.history.HistoryServerException
import io.element.android.libraries.psstl2b.history.RedactionPermissions
import io.element.android.libraries.psstl2b.history.RedactionScope
import kotlinx.coroutines.launch

private data class ClearContext(val title: String, val partnerName: String?, val scope: RedactionScope)

private sealed interface ClearPhase {
    data object Choosing : ClearPhase
    data object Working : ClearPhase
    data object DoneOnlyMe : ClearPhase
    data class Failed(val message: String) : ClearPhase
}

@Composable
internal fun ClearHistoryScreen(service: DefaultPsstL2bService, roomId: RoomId, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var clear by remember { mutableStateOf<ClearContext?>(null) }
    var forEveryone by remember { mutableStateOf(false) }
    var confirmEveryone by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf<ClearPhase>(ClearPhase.Choosing) }
    val progressMap by service.redactionProgress.collectAsState()
    val progress = progressMap[roomId.value]

    LaunchedEffect(roomId) {
        val info = service.client.getRoomInfo(roomId).getOrNull()
        val room = service.client.getRoom(roomId)
        val me = service.client.sessionId.value
        val isOneToOne = info?.isDm == true && (info.activeMembersCount <= 2)
        val partner = if (isOneToOne) room?.getDirectRoomMember() else null
        // The SDK decides (it also knows room v12 creators); the power levels give the numbers for the dialog.
        val sdk = room?.roomPermissions()?.getOrNull()
        val fromState = RedactionPermissions.fromPowerLevels(
            service.historyServer.powerLevels(roomId.value), me, info?.creators?.map { it.value }?.toSet().orEmpty()
        )
        room?.destroy()
        val permissions = if (sdk != null) {
            fromState.copy(canRedactOwn = sdk.canOwnUserRedactOwn(), canRedactOthers = sdk.canOwnUserRedactOther())
        } else {
            fromState
        }
        val name = info?.let(service::roomName) ?: info?.name ?: roomId.value
        val partnerName = partner?.let { service.personName(it.userId, it.displayName) ?: it.userId.value }
        clear = ClearContext(
            title = if (isOneToOne) context.getString(R.string.psst_l2_history_title_dm, partnerName ?: name) else context.getString(R.string.psst_l2_history_title_room, name),
            partnerName = partnerName,
            scope = RedactionScope.resolve(permissions, isOneToOne),
        )
    }

    fun errorText(e: Throwable): String = when (e) {
        is HistoryServerException.Offline, is HistoryServerException.NoSession -> context.getString(R.string.psst_l2_history_error_offline)
        is HistoryServerException.Http -> context.getString(R.string.psst_l2_history_error_server, e.errcode ?: "HTTP ${e.status}")
        else -> context.getString(R.string.psst_l2_history_error_server, e.message ?: e.javaClass.simpleName)
    }

    fun start() {
        val c = clear ?: return
        phase = ClearPhase.Working
        if (!forEveryone) {
            scope.launch {
                phase = runCatching { service.historyService.clearForMe(roomId.value) }
                    .fold({ ClearPhase.DoneOnlyMe }, { ClearPhase.Failed(errorText(it)) })
            }
        } else {
            // Runs in the session: closing this window does not stop it, a restart resumes it (persisted job).
            service.launchInSession {
                runCatching {
                    service.runRedactionJob(roomId.value) { onProgress -> service.historyService.clearForEveryone(roomId.value, c.scope, onProgress) }
                }.onFailure { e -> phase = ClearPhase.Failed(errorText(e)) }
            }
        }
    }

    PsstScreenScaffold(title = stringResource(R.string.psst_l2_history_action), onClose = onClose) {
        val c = clear
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (c == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            Text(c.title, style = MaterialTheme.typography.titleMedium)
            when (val p = phase) {
                ClearPhase.Choosing -> {
                    Text(stringResource(R.string.psst_l2_history_keeps), style = MaterialTheme.typography.bodyMedium)
                    Option(selected = !forEveryone, title = stringResource(R.string.psst_l2_history_only_me), detail = stringResource(R.string.psst_l2_history_only_me_detail)) {
                        forEveryone = false
                    }
                    Option(selected = forEveryone, title = stringResource(R.string.psst_l2_history_everyone), detail = everyoneDetail(c)) {
                        forEveryone = true
                    }
                    Text(stringResource(R.string.psst_l2_history_local_footer), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.psst_l2_history_leave_hint), style = MaterialTheme.typography.bodySmall)
                }
                ClearPhase.Working -> ProgressBlock(progress, forEveryone)
                ClearPhase.DoneOnlyMe -> {
                    Text(stringResource(R.string.psst_l2_history_done_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.psst_l2_history_done_only_me))
                    Text(stringResource(R.string.psst_l2_history_done_footer), style = MaterialTheme.typography.bodySmall)
                }
                is ClearPhase.Failed -> {
                    Text(stringResource(R.string.psst_l2_history_error_title), style = MaterialTheme.typography.titleSmall)
                    Text(p.message, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (c != null && phase == ClearPhase.Choosing) {
            val allowed = !forEveryone || c.scope.ownMessages || c.scope.includesOthers
            Button(
                onClick = { if (forEveryone) confirmEveryone = true else start() },
                enabled = allowed,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            ) { Text(stringResource(R.string.psst_l2_history_action)) }
        } else {
            TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text(stringResource(R.string.psst_l2_close)) }
        }
    }

    if (confirmEveryone) {
        val c = clear
        AlertDialog(
            onDismissRequest = { confirmEveryone = false },
            title = { Text(stringResource(R.string.psst_l2_history_confirm_everyone_title)) },
            text = {
                Text(
                    if (c?.scope?.includesOthers == true) {
                        stringResource(R.string.psst_l2_history_confirm_everyone_both, c.partnerName.orEmpty())
                    } else {
                        stringResource(R.string.psst_l2_history_confirm_everyone_mine)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmEveryone = false; start() }) {
                    Text(stringResource(R.string.psst_l2_history_confirm_everyone_action), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmEveryone = false }) { Text(stringResource(R.string.psst_l2_cancel)) } },
        )
    }
}

@Composable
private fun everyoneDetail(c: ClearContext): String = when {
    !c.scope.ownMessages && !c.scope.includesOthers -> stringResource(R.string.psst_l2_history_everyone_not_allowed)
    else -> when (val others = c.scope.others) {
        RedactionScope.Others.Included -> stringResource(R.string.psst_l2_history_everyone_both, c.partnerName.orEmpty())
        is RedactionScope.Others.NotPermitted -> stringResource(
            R.string.psst_l2_history_everyone_only_mine_dm,
            c.partnerName.orEmpty(),
            others.ownLevel.toString(),
            others.requiredLevel.toString(),
        )
        RedactionScope.Others.NotOneToOne -> stringResource(R.string.psst_l2_history_everyone_only_mine_group)
    }
}

@Composable
private fun Option(selected: Boolean, title: String, detail: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.Top) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(top = 10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ProgressBlock(progress: HistoryRedactionProgress?, forEveryone: Boolean) {
    Text(stringResource(R.string.psst_l2_history_working), style = MaterialTheme.typography.titleSmall)
    if (!forEveryone || progress == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    when (val phase = progress.phase) {
        is HistoryRedactionProgress.Phase.Scanning -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.psst_l2_history_progress_scanning, phase.seen))
        }
        HistoryRedactionProgress.Phase.Redacting -> {
            LinearProgressIndicator(progress = { progress.fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.psst_l2_history_progress_redacting, progress.done + progress.failed, progress.total))
        }
        is HistoryRedactionProgress.Phase.WaitingForServer -> {
            LinearProgressIndicator(progress = { progress.fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.psst_l2_history_progress_waiting, phase.seconds))
        }
        HistoryRedactionProgress.Phase.Finished -> {
            Text(stringResource(R.string.psst_l2_history_done_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.psst_l2_history_done_everyone, progress.done))
            if (progress.failed > 0) Text(stringResource(R.string.psst_l2_history_done_failed, progress.failed))
            Text(stringResource(R.string.psst_l2_history_done_footer), style = MaterialTheme.typography.bodySmall)
            return
        }
    }
    Text(stringResource(R.string.psst_l2_history_working_footer), style = MaterialTheme.typography.bodySmall)
}
