/*
 * PSST (R-2612, L2-02 … L2-12): the Matrix side of channels, topics, checklists, Saved messages, folders and
 * no forwarding — raw state, raw messages, room creation with psst power levels, global account data.
 *
 * The Element X API has no access to custom state contents, raw sends that return the event ID or power-level
 * overrides at room creation, so these go straight to the Rust SDK bindings (as PsstRoomSettingsService does):
 *   state    Room.subscribeToStateEvents + one GET /rooms/{id}/state/{type}/ per room, type and process
 *            (sliding sync does not request custom state types, DECISIONS L2-05), last value kept on the device
 *   send     Room.sendRaw / Room.sendStateEventRaw (the SDK encrypts message-like events in an E2EE room)
 *   create   Client.createRoom with the PsstRoomCreationSpec power levels, join rule and history visibility
 *   account  Client.accountData (local store, filled by the sync) + GET /user/{id}/account_data/{type} — the SDK
 *            has no observer for custom global account data, callers re-read (L2-11).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.api.room.psst.l2a

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstl2a.PsstRoomCreationSpec
import kotlinx.coroutines.flow.Flow

interface PsstL2aMatrixService {
    /**
     * The content JSON of the room state event [eventType] with state key "" (null = not set or removed): the last
     * value known on this device at once, then sync updates and the homeserver's answer.
     */
    fun stateContentFlow(roomId: RoomId, eventType: String): Flow<String?>

    /** Last known content without waiting (room list, action menus). */
    fun cachedStateContent(roomId: RoomId, eventType: String): String?

    /**
     * PSST (R-2612): reads the state from the homeserver now and updates the cache (the sync listener of the SDK does not
     * always report a remote change of a custom state event). Returns the cached value when the request fails.
     */
    suspend fun refreshStateContent(roomId: RoomId, eventType: String): String? = cachedStateContent(roomId, eventType)

    suspend fun sendState(roomId: RoomId, eventType: String, contentJson: String): Result<Unit>

    /** Sends an `m.room.message` with the given content as is and returns its event ID. */
    suspend fun sendMessage(roomId: RoomId, contentJson: String): Result<EventId>

    /** Creates an end-to-end encrypted room as described (never unencrypted, never in the room directory). */
    suspend fun createRoom(spec: PsstRoomCreationSpec): Result<RoomId>

    /** Global account data content from the local store (null = not set or not synced yet). */
    suspend fun accountData(eventType: String): String?

    /** The server copy of a global account data event; success(null) = not set (404). */
    suspend fun fetchAccountData(eventType: String): Result<String?>

    suspend fun setAccountData(eventType: String, contentJson: String): Result<Unit>
}
