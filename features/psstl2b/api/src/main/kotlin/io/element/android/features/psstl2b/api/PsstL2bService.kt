/*
 * PSST (R-2612): what the rest of the app asks the psst L2 features (session scoped).
 *
 * - Custom contact names (L2-19): a person's name and a 1:1 DM's name on this device only; the private settings room
 *   (account data eu.macet.psst.private_store → room ID) is hidden from the room list.
 * - Clear history (L2-18): the cutoff per room (room account data eu.macet.psst.history_cleared, also when set on another
 *   device), applied to the timeline, the room list preview and the local search index.
 * - Local search (L2-14): decrypted timeline items are fed to the encrypted on-device index.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.api

import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.psstl2b.history.HistoryClearedMarker
import kotlinx.coroutines.flow.Flow

interface PsstL2bService {
    /** Emits whenever names, cutoffs or the hidden rooms change (the room list rebuilds then). */
    val changes: Flow<Unit>

    /** My custom name for [userId], or null. */
    fun nickname(userId: UserId): String?

    /** A person's shown name: my custom name > [original]. */
    fun personName(userId: UserId, original: String?): String?

    /** A room's shown name: an explicit room name wins; a 1:1 DM without one shows my custom name of the other person. */
    fun roomName(roomInfo: RoomInfo): String?

    /** Rooms the room list must not show (the private settings room). */
    fun isHiddenRoom(roomId: RoomId): Boolean

    /** The "history cleared" cutoff of a room (null = never cleared). */
    fun historyCutoff(roomId: RoomId): HistoryClearedMarker?

    /** The room list preview text instead of a cleared message ("History cleared"), or null to keep the normal one. */
    fun roomListPreviewOverride(roomId: RoomId, latestEventTimestamp: Long?): CharSequence?

    /**
     * The timeline as psst shows it: messages before the cutoff hidden (pagination stops there), my custom names on the
     * senders, decrypted items fed to the local search index (not in rooms with disappearing messages).
     */
    fun transformTimeline(roomId: RoomId, roomName: () -> String?, items: Flow<List<MatrixTimelineItem>>): Flow<List<MatrixTimelineItem>>

    /** Whether the loaded timeline already reaches the cutoff: paginating further back would only load hidden history. */
    fun isBackPaginationBlocked(roomId: RoomId): Boolean

    /** Runs the session's background work while psst is on screen (name sync, cleared-history index, scheduled sends). */
    suspend fun runWhileVisible()
}
