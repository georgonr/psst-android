/*
 * PSST (A-PUSH): the walkie-talkie pushes of the psst server. They carry no real event: room_id is the PTT room and
 * event_id starts with "$psst_ptt_" ("$psst_ptt_wake_…" or "$psst_ptt_invite_…"), and the body has a "psst_ptt" or
 * "psst_ptt_invite" object {"room_id","sender"[,"parent_room_id"]} — at the top level, in the notification, or in the pusher data
 * (devices[0].data[.default_payload]). Through FCM (Sygnal) the object arrives as a JSON string in the data map.
 * The psst server (D156) also sets notification.type = "eu.macet.psst.ptt_invite" and notification.sender, and may
 * omit the event ID. Parsed here once for every push provider, so they are handled the same way.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A walkie-talkie wake or invite push.
 *
 * @param roomId the room of the marker object ("room_id"), or null when only the event ID marked the push.
 * @param sender the user (ID or name) who calls, or null.
 * @param parentRoomId the walkie room the PTT room belongs to ("parent_room_id", set by the psst server for invites), or null.
 * @param isInvite "$psst_ptt_invite_…" / "psst_ptt_invite": somebody calls me on the walkie-talkie.
 */
data class PsstPttPushMarker(
    val roomId: String?,
    val sender: String?,
    val isInvite: Boolean,
    val parentRoomId: String? = null,
)

object PsstPttPushMarkers {
    const val EVENT_ID_PREFIX = "\$psst_ptt_"
    const val INVITE_EVENT_ID_PREFIX = "\$psst_ptt_invite_"
    const val KEY_WAKE = "psst_ptt"
    const val KEY_INVITE = "psst_ptt_invite"
    const val TYPE_PREFIX = "eu.macet.psst.ptt"
    const val TYPE_INVITE = "eu.macet.psst.ptt_invite"

    /** The event ID used when a walkie-talkie push has none (it is never resolved). */
    fun placeholderEventId(isInvite: Boolean): String = if (isInvite) "${INVITE_EVENT_ID_PREFIX}push" else "${EVENT_ID_PREFIX}wake_push"

    private val json = Json { ignoreUnknownKeys = true }

    fun isPttEventId(eventId: String?): Boolean = eventId?.startsWith(EVENT_ID_PREFIX) == true

    /** FCM: the flat data map (values are strings; the marker object is a JSON string). */
    fun fromMap(eventId: String?, data: Map<String, String?>): PsstPttPushMarker? {
        val invite = data[KEY_INVITE]?.let(::parseObjectString)
        val wake = data[KEY_WAKE]?.let(::parseObjectString)
        return build(
            eventId = eventId,
            type = data["type"],
            notificationSender = data["sender"],
            invite = invite,
            wake = wake,
            hasInviteKey = data.containsKey(KEY_INVITE),
            hasWakeKey = data.containsKey(KEY_WAKE),
        )
    }

    /** UnifiedPush / psst push: the JSON body the homeserver posted to the push gateway. */
    fun fromGatewayBody(eventId: String?, body: String): PsstPttPushMarker? {
        val root = parseObjectString(body)
        val notification = root?.get("notification") as? JsonObject
        val device = (notification?.get("devices") as? JsonArray)?.firstOrNull() as? JsonObject
        val deviceData = device?.get("data") as? JsonObject
        val defaultPayload = deviceData?.get("default_payload")?.let(::asObject)
        val places = listOfNotNull(root, notification, defaultPayload, deviceData)
        val invite = places.firstNotNullOfOrNull { it[KEY_INVITE] }
        val wake = places.firstNotNullOfOrNull { it[KEY_WAKE] }
        return build(
            eventId = eventId ?: notification?.string("event_id"),
            type = notification?.string("type"),
            notificationSender = notification?.string("sender"),
            invite = invite?.let(::asObject),
            wake = wake?.let(::asObject),
            hasInviteKey = invite != null,
            hasWakeKey = wake != null,
        )
    }

    private fun build(
        eventId: String?,
        type: String?,
        notificationSender: String?,
        invite: JsonObject?,
        wake: JsonObject?,
        hasInviteKey: Boolean,
        hasWakeKey: Boolean,
    ): PsstPttPushMarker? {
        val isPttType = type?.startsWith(TYPE_PREFIX) == true
        if (!isPttEventId(eventId) && !isPttType && !hasInviteKey && !hasWakeKey) return null
        val isInvite = eventId?.startsWith(INVITE_EVENT_ID_PREFIX) == true || type == TYPE_INVITE || hasInviteKey
        val content = (if (isInvite) invite ?: wake else wake ?: invite)
        return PsstPttPushMarker(
            roomId = content?.string("room_id"),
            sender = content?.string("sender") ?: notificationSender?.takeIf { it.isNotBlank() },
            isInvite = isInvite,
            parentRoomId = content?.string("parent_room_id")?.takeIf { it.startsWith("!") },
        )
    }

    private fun asObject(element: JsonElement): JsonObject? = when (element) {
        is JsonObject -> element
        is JsonPrimitive -> if (element.isString) parseObjectString(element.content) else null
        else -> null
    }

    private fun parseObjectString(value: String): JsonObject? = try {
        json.parseToJsonElement(value) as? JsonObject
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
}
