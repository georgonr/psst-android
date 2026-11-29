/*
 * PSST (R-2612): services the other features use.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.api

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * "No forwarding / no saving" (DECISIONS L2-12): room state `eu.macet.psst.no_forward` {"enabled": bool}. When on,
 * psst hides forward, copy, save/share media and "Save to Saved". Only a courtesy: other Matrix clients ignore it.
 */
interface PsstNoForwardService {
    fun isEnabledFlow(roomId: RoomId): Flow<Boolean>

    /** Last known value without waiting (action menus). */
    fun isEnabled(roomId: RoomId): Boolean

    /** PSST (R-2612): the value read from the homeserver (short timeout), else the last known one. */
    suspend fun isEnabledNow(roomId: RoomId): Boolean = isEnabled(roomId)

    suspend fun setEnabled(roomId: RoomId, enabled: Boolean): Result<Unit>

    companion object {
        val None = object : PsstNoForwardService {
            override fun isEnabledFlow(roomId: RoomId): Flow<Boolean> = flowOf(false)
            override fun isEnabled(roomId: RoomId): Boolean = false
            override suspend fun setEnabled(roomId: RoomId, enabled: Boolean): Result<Unit> = Result.failure(UnsupportedOperationException())
        }
    }
}

/** What "Save to Saved" copies (DECISIONS L2-10). [text] null = a media message, re-sent by [forwardToRoom]. */
data class PsstSaveRequest(
    val roomId: RoomId,
    val roomName: String,
    val eventId: EventId?,
    val senderId: String,
    val senderName: String,
    val timestampMs: Long,
    val text: String?,
    val forwardToRoom: suspend (RoomId) -> Result<Unit>,
)

/** Saved messages: personal encrypted room, ID in the account data `eu.macet.psst.saved_messages`. */
interface PsstSavedMessagesService {
    /** False only for [None] (screens and tests without the psst feature). */
    val isAvailable: Boolean get() = true

    /** The Saved room of this account (null = none yet / not known). */
    val savedRoomId: StateFlow<RoomId?>

    /** Re-reads the account data (the SDK has no observer for custom account data). */
    suspend fun refresh()

    /** Finds — or with [create] creates — the Saved room. */
    suspend fun resolveRoom(create: Boolean): RoomId?

    suspend fun save(request: PsstSaveRequest): Result<Unit>

    companion object {
        val None = object : PsstSavedMessagesService {
            override val isAvailable = false
            override val savedRoomId: StateFlow<RoomId?> = MutableStateFlow(null)
            override suspend fun refresh() = Unit
            override suspend fun resolveRoom(create: Boolean): RoomId? = null
            override suspend fun save(request: PsstSaveRequest): Result<Unit> = Result.failure(UnsupportedOperationException())
        }
    }
}
