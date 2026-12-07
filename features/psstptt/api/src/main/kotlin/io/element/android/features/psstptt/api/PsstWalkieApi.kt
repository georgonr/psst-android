/*
 * PSST (R-2701-UX, A): the walkie-talkie as its own feature — the „Vysielačka“ tab, the walkie room screen, the create
 * flow (1:1, several people, community), the profile button and the navigation to them from anywhere in the session.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.api

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.psstptt.PsstWalkieStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** A row of the Walkie-talkie tab. */
data class PsstWalkieItem(
    val roomId: RoomId,
    val name: String,
    val avatarUrl: String?,
    val isInvite: Boolean,
    /** Created as a walkie-talkie, but the PTT room was never set up (step 2 failed). */
    val needsSetup: Boolean,
    val iAmConnected: Boolean,
    val status: PsstWalkieStatus,
)

/** A person on the walkie room screen. */
data class PsstWalkiePerson(
    val userId: UserId,
    val name: String,
    val avatarUrl: String?,
    val isSpeaking: Boolean,
)

/** What the walkie room screen shows of a room. */
data class PsstWalkieRoomInfo(
    val roomId: RoomId,
    val name: String,
    val avatarUrl: String?,
    val isEnabled: Boolean,
    val needsSetup: Boolean,
    /** PL ≥ 50: may turn the walkie-talkie on and off. */
    val isAdmin: Boolean,
    val hasJoinedPttRoom: Boolean,
    val connected: List<PsstWalkiePerson>,
    val speaker: String?,
)

/** A community, group or channel the create flow offers. */
data class PsstWalkieChoice(
    val roomId: RoomId,
    val name: String,
    val avatarUrl: String?,
    val subtitle: String? = null,
)

/** Session scope: the walkie-talkie list and its rooms. */
interface PsstWalkieService {
    /** The Walkie-talkie tab, sorted (connected here, anyone connected, last activity). */
    val items: Flow<List<PsstWalkieItem>>

    fun roomInfo(roomId: RoomId): Flow<PsstWalkieRoomInfo?>

    /** Reuses the 1:1 walkie room with [userId] (A0.3) or creates it; the PTT room is set up too. */
    suspend fun openOrCreateDirect(userId: UserId): Result<RoomId>

    suspend fun createGroup(name: String, invite: List<UserId>): Result<RoomId>

    suspend fun createForCommunity(spaceId: RoomId, name: String): Result<RoomId>

    /** The existing enable flow (no marker) for a group or channel where I am PL ≥ 50. */
    suspend fun enable(roomId: RoomId): Result<Unit>

    /** Finishes step 2 when the marker is there but the walkie-talkie was never set up (creator / PL ≥ 50 only). */
    suspend fun finishSetupIfNeeded(roomId: RoomId)

    /** Communities where I am PL ≥ 50. */
    suspend fun adminCommunities(): List<PsstWalkieChoice>

    /** The groups and channels of [spaceId] where I am PL ≥ 50 and the walkie-talkie is off. */
    suspend fun adminRoomsOf(spaceId: RoomId): List<PsstWalkieChoice>

    /** People for the contact pickers: DM partners and members of my rooms, then the user directory for [query]. */
    suspend fun people(query: String): List<PsstWalkiePerson>

    suspend fun acceptInvite(roomId: RoomId): Result<Unit>
    suspend fun declineInvite(roomId: RoomId): Result<Unit>
}

/** Where a walkie-talkie request goes (collected by the logged-in flow). */
sealed interface PsstWalkieRequest {
    data class Open(val roomId: RoomId) : PsstWalkieRequest
    data object Create : PsstWalkieRequest
}

/** Session scope: navigation to the walkie-talkie from any screen, and the tab of the home screen. */
interface PsstWalkieUi {
    val requests: Flow<PsstWalkieRequest>

    fun open(roomId: RoomId)
    fun create()

    /** A4: the 1:1 walkie room with [userId] (reused or created), then its screen. */
    fun openDirect(userId: UserId)

    /** The content of the „Vysielačka“ tab. */
    @Composable
    fun HomeTab(contentPadding: PaddingValues, modifier: Modifier)

    companion object {
        val None = object : PsstWalkieUi {
            override val requests: Flow<PsstWalkieRequest> = emptyFlow()
            override fun open(roomId: RoomId) = Unit
            override fun create() = Unit
            override fun openDirect(userId: UserId) = Unit

            @Composable
            override fun HomeTab(contentPadding: PaddingValues, modifier: Modifier) = Unit
        }
    }
}

/** Provided by the logged-in flow, so any screen of the session can open the walkie-talkie. */
val LocalPsstWalkieUi = staticCompositionLocalOf { PsstWalkieUi.None }

/** The walkie room screen and the create flow, pushed by the logged-in flow. */
interface PsstWalkieEntryPoint {
    fun createRoomNode(parentNode: Node, buildContext: BuildContext, roomId: RoomId, callback: Callback): Node
    fun createCreateNode(parentNode: Node, buildContext: BuildContext, callback: Callback): Node

    interface Callback : Plugin {
        /** Another walkie room (room switcher, or the new room after creating). */
        fun openWalkie(roomId: RoomId, replaceCurrent: Boolean)

        /** „Rozhovor“: the text chat of the same room. */
        fun openChat(roomId: RoomId)

        /** Admin: the room settings (turn off). */
        fun openSettings(roomId: RoomId)

        fun close()
    }
}
