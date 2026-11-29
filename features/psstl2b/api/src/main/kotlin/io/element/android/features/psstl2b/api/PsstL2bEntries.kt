/*
 * PSST (R-2612): the entry points of the psst L2 screens. Each opens PsstL2bActivity (features/psstl2b/impl) for the
 * session that is on screen, so the shared screens (composer menu, room details, room list, profile, search) only add a
 * row and never navigate themselves.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.api

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.ListItemStyle
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId

enum class PsstL2bScreen {
    GIF, SCHEDULE, SCHEDULED_LIST, CLEAR_HISTORY, NICKNAME, SEARCH, ROUND_VIDEO
}

object PsstL2bLauncher {
    const val ACTIVITY = "io.element.android.features.psstl2b.impl.ui.PsstL2bActivity"
    const val EXTRA_SCREEN = "psst_l2b_screen"
    const val EXTRA_ROOM_ID = "psst_l2b_room_id"
    const val EXTRA_USER_ID = "psst_l2b_user_id"

    fun open(context: Context, screen: PsstL2bScreen, roomId: RoomId? = null, userId: UserId? = null) {
        val intent = Intent()
            .setClassName(context.packageName, ACTIVITY)
            .putExtra(EXTRA_SCREEN, screen.name)
            .putExtra(EXTRA_ROOM_ID, roomId?.value)
            .putExtra(EXTRA_USER_ID, userId?.value)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

@Composable
private fun EntryRow(text: String, icon: IconSource, style: ListItemStyle = ListItemStyle.Default, onClick: () -> Unit) {
    ListItem(
        leadingContent = ListItemContent.Icon(icon),
        style = style,
        onClick = onClick,
        content = { Text(text) },
    )
}

/** Rows of the composer "+" menu: round video, GIF, schedule. [onOpened] closes the menu. */
@Composable
fun PsstComposerAttachmentItems(roomId: RoomId, onOpened: () -> Unit) {
    val context = LocalContext.current
    fun open(screen: PsstL2bScreen) {
        onOpened()
        PsstL2bLauncher.open(context, screen, roomId)
    }
    EntryRow(stringResource(R.string.psst_l2_attach_round_video), IconSource.Vector(CompoundIcons.VideoCall())) { open(PsstL2bScreen.ROUND_VIDEO) }
    EntryRow(stringResource(R.string.psst_l2_attach_gif), IconSource.Vector(CompoundIcons.Image())) { open(PsstL2bScreen.GIF) }
    EntryRow(stringResource(R.string.psst_l2_attach_schedule), IconSource.Vector(CompoundIcons.Time())) { open(PsstL2bScreen.SCHEDULE) }
}

/** Rows of the room details: scheduled messages, search with filters, custom name of a DM partner, clear history. */
@Composable
fun PsstRoomDetailsItems(roomId: RoomId, dmUserId: UserId?) {
    val context = LocalContext.current
    EntryRow(stringResource(R.string.psst_l2_scheduled_in_chat), IconSource.Vector(CompoundIcons.Time())) {
        PsstL2bLauncher.open(context, PsstL2bScreen.SCHEDULED_LIST, roomId)
    }
    EntryRow(stringResource(R.string.psst_l2_search_in_chat), IconSource.Vector(CompoundIcons.Search())) {
        PsstL2bLauncher.open(context, PsstL2bScreen.SEARCH, roomId)
    }
    if (dmUserId != null) {
        EntryRow(stringResource(R.string.psst_l2_contacts_section_title), IconSource.Vector(CompoundIcons.Edit())) {
            PsstL2bLauncher.open(context, PsstL2bScreen.NICKNAME, roomId, dmUserId)
        }
    }
    EntryRow(stringResource(R.string.psst_l2_history_action), IconSource.Vector(CompoundIcons.History()), style = ListItemStyle.Destructive, onClick = {
        PsstL2bLauncher.open(context, PsstL2bScreen.CLEAR_HISTORY, roomId)
    })
}

/** Row of the room list long-press menu. */
@Composable
fun PsstClearHistoryMenuItem(roomId: RoomId, onOpened: () -> Unit) {
    val context = LocalContext.current
    EntryRow(stringResource(R.string.psst_l2_history_action), IconSource.Vector(CompoundIcons.History())) {
        onOpened()
        PsstL2bLauncher.open(context, PsstL2bScreen.CLEAR_HISTORY, roomId)
    }
}

/** Row of a person's profile: "Custom name" (edit / restore original name). */
@Composable
fun PsstNicknameProfileItem(userId: UserId, nickname: String?) {
    val context = LocalContext.current
    ListItem(
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Edit())),
        supportingContent = nickname?.let { { Text(it) } },
        onClick = { PsstL2bLauncher.open(context, PsstL2bScreen.NICKNAME, userId = userId) },
        content = { Text(stringResource(R.string.psst_l2_contacts_section_title)) },
    )
}

/** Row of the global search: the local index with filters. */
@Composable
fun PsstLocalSearchEntry() {
    val context = LocalContext.current
    EntryRow(stringResource(R.string.psst_l2_search_local), IconSource.Vector(CompoundIcons.Search())) {
        PsstL2bLauncher.open(context, PsstL2bScreen.SEARCH)
    }
}
