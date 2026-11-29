/*
 * PSST (R-2612, L2-10, L2-11): folder tabs above the room list filters and the pinned Saved row.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.organize

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.ContributesBinding
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstl2a.api.PsstHomeExtension
import io.element.android.features.psstl2a.api.PsstHomeState
import io.element.android.features.psstl2a.api.R
import io.element.android.features.psstl2a.impl.PsstChip
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

@ContributesBinding(SessionScope::class)
class DefaultPsstHomeExtension(
    private val controller: PsstHomeController,
) : PsstHomeExtension {
    @Composable
    override fun present(isFiltering: Boolean): PsstHomeState {
        LaunchedEffect(Unit) {
            controller.start()
            while (true) {
                controller.refresh()
                delay(30.seconds)
            }
        }
        val filter by controller.folders.filterRoomIds.collectAsState()
        val selected by controller.folders.selectedFolderId.collectAsState()
        val savedRoomId by controller.saved.savedRoomId.collectAsState()
        val joined by controller.joinedRoomIds.collectAsState()
        val pinned = savedRoomId?.takeIf { it.value in joined }
        return PsstHomeState(
            folderRoomIds = filter?.map(::RoomId)?.toImmutableSet(),
            pinnedSavedRoomId = pinned,
            showPinnedSaved = !isFiltering && selected == null,
            folderTabs = { modifier -> PsstFolderTabs(controller, modifier) },
            savedRow = { onOpenRoom -> PsstSavedRow(controller, exists = pinned != null, onOpenRoom = onOpenRoom) },
        )
    }
}

@Composable
private fun PsstFolderTabs(controller: PsstHomeController, modifier: Modifier) {
    val model = controller.folders
    val set by model.folderSet.collectAsState()
    val selected by model.selectedFolderId.collectAsState()
    val chats by model.chats.collectAsState()
    val error by model.error.collectAsState()
    var showManager by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (set.folders.isNotEmpty()) {
            PsstChip(text = stringResource(R.string.psst_folder_all), selected = selected == null, onClick = { model.select(null) })
            for (folder in set.folders) {
                val unread = chats.count { it.isUnread && folder.contains(it) }
                PsstChip(
                    text = folder.title + if (unread > 0) " · $unread" else "",
                    selected = selected == folder.id,
                    onClick = { model.select(if (selected == folder.id) null else folder.id) },
                    onLongClick = { showManager = true },
                )
            }
        }
        IconButton(onClick = { showManager = true }) {
            Icon(
                imageVector = if (set.folders.isEmpty()) CompoundIcons.Plus() else CompoundIcons.Edit(),
                contentDescription = stringResource(if (set.folders.isEmpty()) R.string.psst_folders_create else R.string.psst_folders_edit),
            )
        }
        if (set.folders.isEmpty()) {
            Text(text = stringResource(R.string.psst_folders_title))
        }
    }
    if (showManager) {
        PsstFoldersManagerDialog(model = model, onDismiss = { showManager = false })
    }
    error?.let {
        ErrorDialog(content = stringResource(it), onSubmit = model::dismissError)
    }
}

@Composable
private fun PsstSavedRow(controller: PsstHomeController, exists: Boolean, onOpenRoom: (RoomId) -> Unit) {
    val scope = rememberCoroutineScope()
    var isWorking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    ListItem(
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.PinSolid())),
        content = { Text(stringResource(R.string.psst_saved_title)) },
        supportingContent = {
            Text(stringResource(if (exists) R.string.psst_saved_empty_hint else R.string.psst_saved_create_hint))
        },
        trailingContent = ListItemContent.Text(stringResource(R.string.psst_saved_pinned)),
        enabled = !isWorking,
        onClick = {
            val roomId = controller.saved.savedRoomId.value
            if (exists && roomId != null) {
                onOpenRoom(roomId)
            } else {
                isWorking = true
                scope.launch {
                    val created = controller.saved.resolveRoom(create = true)
                    isWorking = false
                    if (created != null) onOpenRoom(created) else failed = true
                }
            }
        },
    )
    if (failed) {
        ErrorDialog(content = stringResource(R.string.psst_saved_create_failed), onSubmit = { failed = false })
    }
}
