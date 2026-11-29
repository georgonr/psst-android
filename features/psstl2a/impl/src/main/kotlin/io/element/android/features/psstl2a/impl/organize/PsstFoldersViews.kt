/*
 * PSST (R-2612, L2-11): managing folders (list, order, suggestions) and the folder editor (include / exclude rules).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.organize

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstl2a.api.R
import io.element.android.features.psstl2a.impl.PsstFooter
import io.element.android.features.psstl2a.impl.PsstFullScreenDialog
import io.element.android.features.psstl2a.impl.PsstSectionHeader
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.psstl2a.PsstChatInfo
import io.element.android.libraries.psstl2a.PsstFolder
import io.element.android.libraries.ui.strings.CommonStrings

@Composable
internal fun PsstFoldersManagerDialog(model: PsstFoldersModel, onDismiss: () -> Unit) {
    val set by model.folderSet.collectAsState()
    val chats by model.chats.collectAsState()
    // null = closed, Pair(folder or null for a new one)
    var editing by remember { mutableStateOf<Pair<PsstFolder?, Boolean>?>(null) }
    PsstFullScreenDialog(
        title = stringResource(R.string.psst_folders_title),
        dismissText = stringResource(CommonStrings.action_done),
        onDismiss = onDismiss,
    ) {
        if (set.isReadOnly) PsstFooter(stringResource(R.string.psst_folders_read_only))
        set.folders.forEachIndexed { index, folder ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                ListItem(
                    modifier = Modifier.weight(1f),
                    content = { Text(folder.title) },
                    supportingContent = { Text(stringResource(R.string.psst_folder_chat_count, chats.count { folder.contains(it) })) },
                    enabled = !set.isReadOnly,
                    onClick = { editing = folder to false },
                )
                IconButton(onClick = { model.move(index, -1) }, enabled = index > 0 && !set.isReadOnly) {
                    Icon(CompoundIcons.ChevronUp(), contentDescription = stringResource(R.string.psst_folder_move_left))
                }
                IconButton(onClick = { model.move(index, 1) }, enabled = index < set.folders.lastIndex && !set.isReadOnly) {
                    Icon(CompoundIcons.ChevronDown(), contentDescription = stringResource(R.string.psst_folder_move_right))
                }
                IconButton(onClick = { model.delete(folder.id) }, enabled = !set.isReadOnly) {
                    Icon(CompoundIcons.Delete(), contentDescription = stringResource(R.string.psst_folder_delete))
                }
            }
        }
        if (!set.isReadOnly) {
            ListItem(
                leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Plus())),
                content = { Text(stringResource(R.string.psst_folders_create)) },
                onClick = { editing = null to true },
            )
            val suggestions = model.suggestions(
                unread = stringResource(R.string.psst_folder_suggest_unread),
                direct = stringResource(R.string.psst_folder_suggest_direct),
                groups = stringResource(R.string.psst_folder_suggest_groups),
                channels = stringResource(R.string.psst_folder_suggest_channels),
            )
            if (suggestions.isNotEmpty()) {
                PsstSectionHeader(stringResource(R.string.psst_folders_suggested))
                for (suggestion in suggestions) {
                    ListItem(
                        content = { Text(suggestion.name) },
                        trailingContent = ListItemContent.Custom {
                            TextButton(text = stringResource(R.string.psst_folders_add), onClick = { model.addSuggestion(suggestion) })
                        },
                    )
                }
            }
        }
        PsstFooter(stringResource(R.string.psst_folders_footer))
    }
    editing?.let { (folder, _) ->
        PsstFolderEditorDialog(
            folder = folder,
            chats = chats,
            onSave = {
                model.save(it)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
internal fun PsstFolderEditorDialog(
    folder: PsstFolder?,
    chats: List<PsstChatInfo>,
    onSave: (PsstFolder) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf(folder ?: PsstFolder(name = "")) }
    val sortedChats = remember(chats) { chats.filter { it.isJoined }.sortedBy { it.name.lowercase() } }
    val validation = when {
        draft.name.isBlank() -> stringResource(R.string.psst_editor_need_name)
        !draft.hasInclusionRule -> stringResource(R.string.psst_editor_need_rule)
        else -> null
    }
    PsstFullScreenDialog(
        title = stringResource(if (folder == null) R.string.psst_editor_new else R.string.psst_editor_edit),
        dismissText = stringResource(CommonStrings.action_cancel),
        onDismiss = onDismiss,
        confirmText = stringResource(CommonStrings.action_save),
        confirmEnabled = draft.isValid,
        onConfirm = {
            val emoji = draft.emoji?.trim()?.let { if (it.isEmpty()) null else String(Character.toChars(it.codePointAt(0))) }
            onSave(draft.copy(name = draft.name.trim(), emoji = emoji))
        },
    ) {
        Row {
            TextField(
                value = draft.emoji.orEmpty(),
                onValueChange = { draft = draft.copy(emoji = it.take(4)) },
                placeholder = stringResource(R.string.psst_editor_emoji),
                singleLine = true,
                modifier = Modifier.weight(0.3f).padding(end = 8.dp),
            )
            TextField(
                value = draft.name,
                onValueChange = { draft = draft.copy(name = it) },
                placeholder = stringResource(R.string.psst_editor_name),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        PsstSectionHeader(stringResource(R.string.psst_editor_include))
        RuleSwitch(R.string.psst_rule_direct, draft.includeDirect) { draft = draft.copy(includeDirect = it) }
        RuleSwitch(R.string.psst_rule_groups, draft.includeGroups) { draft = draft.copy(includeGroups = it) }
        RuleSwitch(R.string.psst_rule_channels, draft.includeChannels) { draft = draft.copy(includeChannels = it) }
        PsstSectionHeader(stringResource(R.string.psst_editor_exclude))
        RuleSwitch(R.string.psst_rule_exclude_read, draft.excludeRead) { draft = draft.copy(excludeRead = it) }
        RuleSwitch(R.string.psst_rule_exclude_muted, draft.excludeMuted) { draft = draft.copy(excludeMuted = it) }
        Text(
            text = validation ?: stringResource(R.string.psst_editor_preview, sortedChats.count { draft.contains(it) }),
            style = ElementTheme.typography.fontBodySmRegular,
            color = if (validation != null) ElementTheme.colors.textCriticalPrimary else ElementTheme.colors.textSecondary,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        for (chat in sortedChats) {
            val included = chat.id in draft.includedRoomIDs
            val excluded = chat.id in draft.excludedRoomIDs
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = chat.name,
                    modifier = Modifier.weight(1f),
                    color = ElementTheme.colors.textPrimary,
                    maxLines = 1,
                )
                // A chat is either included or excluded explicitly, never both.
                TextButton(
                    text = (if (included) "✓ " else "") + stringResource(R.string.psst_rule_chat_include),
                    onClick = {
                        draft = if (included) {
                            draft.copy(includedRoomIDs = draft.includedRoomIDs - chat.id)
                        } else {
                            draft.copy(includedRoomIDs = draft.includedRoomIDs + chat.id, excludedRoomIDs = draft.excludedRoomIDs - chat.id)
                        }
                    },
                )
                TextButton(
                    text = (if (excluded) "✓ " else "") + stringResource(R.string.psst_rule_chat_exclude),
                    onClick = {
                        draft = if (excluded) {
                            draft.copy(excludedRoomIDs = draft.excludedRoomIDs - chat.id)
                        } else {
                            draft.copy(excludedRoomIDs = draft.excludedRoomIDs + chat.id, includedRoomIDs = draft.includedRoomIDs - chat.id)
                        }
                    },
                )
            }
        }
        PsstFooter(stringResource(R.string.psst_folders_footer))
    }
}

@Composable
private fun RuleSwitch(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        content = { Text(stringResource(label)) },
        trailingContent = ListItemContent.Switch(checked = checked),
        onClick = { onChange(!checked) },
    )
}
