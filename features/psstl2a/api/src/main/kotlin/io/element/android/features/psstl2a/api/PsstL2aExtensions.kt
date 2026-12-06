/*
 * PSST (R-2612): composable extension points the upstream screens call (messages, room details, home), so that the
 * psst L2 UI lives in this feature and the upstream files only get a slot each.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.collections.immutable.ImmutableSet

/** Navigation and actions the messages screen offers to the psst UI. */
interface PsstMessagesCallbacks {
    /** Opens a thread of this room (topics). */
    fun openThread(rootEventId: EventId)

    /** Opens another room, optionally on a thread (channel ⇄ discussion, comments). */
    fun openRoom(roomId: RoomId, threadRootEventId: EventId?, via: List<String>)

    /** Toggles the own reaction [key] on an event of the shown timeline (checklist ticks). */
    fun toggleReaction(eventId: EventId, key: String)

    /** PSST (R-2701, B3): opens a post of another room ("Forwarded from <channel>"). */
    fun openEvent(roomId: RoomId, eventId: EventId, via: List<String>) = openRoom(roomId, null, via)
}

/** Provided around a messages screen; read by the timeline (checklists, channel posts) and the composer menu. */
@Stable
interface PsstTimelineExtras {
    val ownUserId: String? get() = null

    /** Channel / discussion banner, topic tabs and the psst dialogs, above the timeline. */
    @Composable
    fun Header(modifier: Modifier) = Unit

    /**
     * PSST (R-2701, B3): under a message — "Forwarded from <channel>" for posts forwarded with their source.
     * [originalJson] is the event's original JSON (decrypted).
     */
    @Composable
    fun ForwardedFrom(eventId: EventId?, isMine: Boolean, originalJson: () -> String?) = Unit

    /** Under a message of a channel room: the comments button. */
    @Composable
    fun BelowEvent(eventId: EventId?, body: String?) = Unit

    /** Extra entries in the composer's attachment menu (checklist, new topic). */
    @Composable
    fun AttachmentMenuItems(dismiss: () -> Unit) = Unit

    fun toggleChecklistReaction(eventId: EventId, key: String) = Unit

    companion object {
        val None = object : PsstTimelineExtras {}
    }
}

val LocalPsstTimelineExtras = staticCompositionLocalOf<PsstTimelineExtras> { PsstTimelineExtras.None }

/** Room scope: wraps the messages screen and provides [LocalPsstTimelineExtras]. */
interface PsstMessagesExtension {
    /** [threadRootEventId]: the thread shown, null for the room's main timeline. */
    @Composable
    fun Provide(threadRootEventId: EventId?, callbacks: PsstMessagesCallbacks, content: @Composable () -> Unit)

    companion object {
        val None = object : PsstMessagesExtension {
            @Composable
            override fun Provide(threadRootEventId: EventId?, callbacks: PsstMessagesCallbacks, content: @Composable () -> Unit) = content()
        }
    }
}

/** Room scope: the psst sections of the room details (channel info, topics toggle, no forwarding). */
interface PsstRoomDetailsExtension {
    @Composable
    fun Sections(openRoom: (RoomId) -> Unit)

    companion object {
        val None = object : PsstRoomDetailsExtension {
            @Composable
            override fun Sections(openRoom: (RoomId) -> Unit) = Unit
        }
    }
}

/** Home: folder tabs above the room list filters and the pinned Saved row. */
@Immutable
data class PsstHomeState(
    /** The rooms of the selected folder tab, null = "All". */
    val folderRoomIds: ImmutableSet<RoomId>?,
    /** The Saved room shown pinned (and left out of the list) — only in the plain "All" list. */
    val pinnedSavedRoomId: RoomId?,
    val showPinnedSaved: Boolean,
    val folderTabs: @Composable (Modifier) -> Unit,
    val savedRow: @Composable (onOpenRoom: (RoomId) -> Unit) -> Unit,
) {
    companion object {
        val Empty = PsstHomeState(folderRoomIds = null, pinnedSavedRoomId = null, showPinnedSaved = false, folderTabs = {}, savedRow = {})
    }
}

interface PsstHomeExtension {
    /** [isFiltering]: a filter chip, a space filter or the search is active (the Saved row is then not pinned). */
    @Composable
    fun present(isFiltering: Boolean): PsstHomeState

    companion object {
        val None = object : PsstHomeExtension {
            @Composable
            override fun present(isFiltering: Boolean) = PsstHomeState.Empty
        }
    }
}
