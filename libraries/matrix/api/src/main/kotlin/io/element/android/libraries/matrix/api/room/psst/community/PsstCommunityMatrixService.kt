/*
 * PSST (R-2701): the Matrix side of communities (spaces), welcome messages and their re-posts.
 *
 * The Element X API has no raw createRoom, no state with a state key, no custom message-like sends and no access to
 * custom events, so these go to the homeserver with the session's token (as PsstL2aMatrixService does for reads) or to
 * the Rust SDK bindings:
 *   createRoom  POST /createRoom with the exact body of the spec (the space: m.space, power levels, join rule)
 *   state       PUT/GET /rooms/{id}/state/{type}/{stateKey}, GET /rooms/{id}/state (children of a space)
 *   kick        POST /rooms/{id}/kick (works for joined, invited and knocking members)
 *   events      Room.sendRaw (encrypted in an E2EE room), Room.subscribeToMessageLikeEvents (decrypted, live)
 *   members     Room.subscribeToStateEvents(m.room.member) — the members the device knows, with their timestamps
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.api.room.psst.community

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.flow.Flow

/** A raw event (content JSON as sent; decrypted for encrypted rooms). Timestamps are origin_server_ts in ms. */
data class PsstRawEvent(
    val eventId: String,
    val eventType: String,
    val sender: String,
    val stateKey: String?,
    val timestamp: Long,
    val contentJson: String,
)

interface PsstCommunityMatrixService {
    val ownUserId: String

    /** `POST /createRoom` with [bodyJson] as is. */
    suspend fun createRoom(bodyJson: String): Result<RoomId>

    suspend fun sendState(roomId: RoomId, eventType: String, stateKey: String, contentJson: String): Result<Unit>

    /** The content of a state event; success(null) when it is not set (404). */
    suspend fun fetchState(roomId: RoomId, eventType: String, stateKey: String = ""): Result<String?>

    /** All state events of a room (`GET /rooms/{id}/state`, a JSON array). */
    suspend fun fetchAllState(roomId: RoomId): Result<List<PsstRawEvent>>

    suspend fun kick(roomId: RoomId, userId: String, reason: String?): Result<Unit>

    /**
     * Sends a message-like event of [eventType] (encrypted in an E2EE room) and returns its ID. Fails with
     * [PsstUnsignedDeviceException] when the SDK refuses to encrypt for a verified user's unsigned device.
     */
    suspend fun sendEvent(roomId: RoomId, eventType: String, contentJson: String): Result<EventId>

    /** The decrypted events of [eventType] the syncs bring from now on. */
    fun liveEvents(roomId: RoomId, eventType: String): Flow<PsstRawEvent>

    /** The room's `m.room.member` events known on this device (state key = user ID), again after every change. */
    fun memberEvents(roomId: RoomId): Flow<List<PsstRawEvent>>

    /** origin_server_ts of an event (from the local cache or the homeserver), null when unknown. */
    suspend fun eventTimestamp(roomId: RoomId, eventId: EventId): Long?
}

/**
 * PSST (R-2701-UX QA, Q4): the SDK refused to encrypt because a verified user — [isOwnAccount]: this account — has a
 * device its owner did not sign (`VerifiedUserHasUnsignedDevice`). Room.sendRaw bypasses the send queue, so there is
 * no send handle for Room.ignoreDeviceTrustAndResend: the user has to verify / sign out the device, or "send anyway"
 * once in the timeline (which marks the devices as ignored for every later send).
 */
class PsstUnsignedDeviceException(val isOwnAccount: Boolean, cause: Throwable? = null) :
    Exception("VerifiedUserHasUnsignedDevice", cause) {
    companion object {
        /**
         * Reads the SDK's error text (message and debug details): the exception when it is the unsigned device error,
         * else null. The debug details list the users (`{"@user:server": [...]}`); without them, own account is assumed.
         */
        fun fromErrorText(text: String, ownUserId: String, cause: Throwable? = null): PsstUnsignedDeviceException? {
            if (!text.contains("VerifiedUserHasUnsignedDevice") && !text.contains("unsigned device", ignoreCase = true)) return null
            val users = USER_ID.findAll(text).map { it.groupValues[1] }.toSet()
            return PsstUnsignedDeviceException(isOwnAccount = users.isEmpty() || ownUserId in users, cause = cause)
        }

        private val USER_ID = Regex("\"(@[^\"\\s:]+:[^\"\\s]+)\"")
    }
}
