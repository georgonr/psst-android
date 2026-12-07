/*
 * PSST (R-2701, F): the walkie-talkie ("Vysielačka") — what the other features use.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.psstptt.PsstPttState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/** Session scope: the walkie-talkie of groups and channels. */
interface PsstPttService {
    /** `eu.macet.psst.ptt` of [parentId] (null = never set). */
    fun stateFlow(parentId: RoomId): Flow<PsstPttState?>

    /**
     * Admins (PL ≥ 50): on creates the PTT room (or reuses the known one) and sets the state; off sets the state only,
     * the PTT room stays.
     */
    suspend fun setEnabled(parentId: RoomId, enabled: Boolean): Result<Unit>

    /**
     * Joins the walkie-talkie of [parentId] (disconnects another one first): joins the PTT room, mutes its push rule,
     * starts the foreground service and the muted, audio-only MatrixRTC session. Fails with [PsstPttConnectException].
     */
    suspend fun connect(parentId: RoomId, roomName: String): Result<Unit>

    /** Checks the create type of the rooms that look like PTT rooms, so the lists hide exactly the PTT rooms. */
    suspend fun runWhileVisible()

    companion object {
        val None = object : PsstPttService {
            override fun stateFlow(parentId: RoomId): Flow<PsstPttState?> = flowOf(null)
            override suspend fun setEnabled(parentId: RoomId, enabled: Boolean) = Result.failure<Unit>(UnsupportedOperationException())
            override suspend fun connect(parentId: RoomId, roomName: String) = Result.failure<Unit>(UnsupportedOperationException())
            override suspend fun runWhileVisible() = Unit
        }
    }
}

/** App scope: the rooms no list shows (room list, search, forward and share targets). */
interface PsstPttHiddenRooms {
    /** Emits when the set of hidden rooms changed (the lists rebuild then). */
    val changes: Flow<Unit>

    fun isHidden(info: RoomInfo): Boolean

    companion object {
        val None = object : PsstPttHiddenRooms {
            override val changes: Flow<Unit> = emptyFlow()
            override fun isHidden(info: RoomInfo) = false
        }
    }
}

/** The connected walkie-talkie (one at a time, in any session). */
data class PsstPttSessionState(
    val sessionId: SessionId,
    val parentRoomId: RoomId,
    val pttRoomId: RoomId?,
    val roomName: String,
    val connection: Connection,
    val floor: Floor,
    /** PSST (R-2701-UX QA, Q4): why the last take could not be sent (shown until dismissed or the next press). */
    val sendFailure: SendFailure? = null,
) {
    enum class SendFailure {
        /** This (verified) account has a device it did not sign: the SDK refuses to encrypt. */
        OWN_UNSIGNED_DEVICE,

        /** Another verified member has a device they did not sign. */
        MEMBER_UNSIGNED_DEVICE,

        /** Any other failure (network, room not available). */
        OTHER,
    }

    enum class Connection {
        /** Joining the PTT room. */
        JOINING,

        /** Joining the MatrixRTC session. */
        CONNECTING,
        CONNECTED,
        FAILED,
    }

    sealed interface Floor {
        data object Idle : Floor

        /** This device transmits. */
        data class Transmitting(val secondsLeft: Int) : Floor

        /** Somebody else holds the floor and this device pressed: busy. [userId] = the holder (PSST R-2701-UX QA). */
        data class Busy(val name: String, val userId: String) : Floor

        /** Somebody else talks. [userId] = the holder (PSST R-2701-UX QA). */
        data class Receiving(val name: String, val userId: String) : Floor
    }

    val isTransmitting: Boolean get() = floor is Floor.Transmitting
}

enum class PsstPttConnectError {
    NO_MICROPHONE_PERMISSION,
    IN_CALL,
    NOT_ENABLED,
    FAILED,
}

/** App scope: the walkie-talkie session (MatrixRTC through the call stack, the floor, the foreground service). */
interface PsstPttSessionManager {
    val state: StateFlow<PsstPttSessionState?>

    /** Hangs up the session and leaves the PTT room. */
    fun disconnect()

    /** Talk button down / up. */
    fun press()
    fun release()

    /** The notification's "Talk": start or stop transmitting. */
    fun toggleTalk()

    /** Hides [PsstPttSessionState.sendFailure]. */
    fun dismissSendFailure() = Unit

    companion object {
        val None = object : PsstPttSessionManager {
            override val state: StateFlow<PsstPttSessionState?> = MutableStateFlow(null)
            override fun disconnect() = Unit
            override fun press() = Unit
            override fun release() = Unit
            override fun toggleTalk() = Unit
        }
    }
}

/** The failure of [PsstPttService.connect]. */
class PsstPttConnectException(val error: PsstPttConnectError, cause: Throwable? = null) : Exception(error.name, cause)

/** Room scope (the parent group or channel): the bar on the messages screen and the admin toggle in the room details. */
interface PsstPttRoomExtension {
    /** The „Vysielačka“ bar under the top bar, shown while the walkie-talkie is on. */
    @Composable
    fun Bar(modifier: Modifier)

    /** The admin section of the room details (on / off). */
    @Composable
    fun Settings()

    /**
     * PSST (R-2701-UX, A5): the walkie-talkie icon of the room header — on: opens the walkie room screen; off and
     * PL ≥ 50: the enable dialog; otherwise (and in DMs while off) nothing.
     */
    @Composable
    fun HeaderAction() = Unit

    companion object {
        val None = object : PsstPttRoomExtension {
            @Composable
            override fun Bar(modifier: Modifier) = Unit

            @Composable
            override fun Settings() = Unit
        }
    }
}

/** Provided by the messages screen so the timeline header can show the bar. */
val LocalPsstPttRoomExtension = staticCompositionLocalOf { PsstPttRoomExtension.None }
