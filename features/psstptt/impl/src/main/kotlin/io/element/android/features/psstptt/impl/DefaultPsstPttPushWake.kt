/*
 * PSST (A-PUSH): a walkie-talkie wake / invite push of the psst server (FCM or psst push).
 *  - this walkie-talkie is connected now (session running): logged and ignored (the server repeats invites at most
 *    every 10 min, also to connected members);
 *  - otherwise a notification „{meno} ťa volá na vysielačku“ that opens the walkie room screen. When this
 *    walkie-talkie was connected and the process was killed (PsstPttLastConnection still set), tapping it connects
 *    again at once: Android does not let a microphone foreground service start from the background (while-in-use
 *    restriction, SecurityException on Android 14+), so the restart happens when the user opens the app.
 * The pushed event is never resolved. Every step is logged with the tag "PsstPush".
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.psstl2b.api.PsstNicknameReader
import io.element.android.features.psstptt.api.PsstPttPushWake
import io.element.android.features.psstptt.api.PsstPttSessionManager
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.features.psstptt.api.R
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.designsystem.utils.CommonDrawables
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClientProvider
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.core.UserId
import kotlinx.coroutines.withTimeoutOrNull

@ContributesBinding(AppScope::class)
class DefaultPsstPttPushWake(
    @ApplicationContext private val context: Context,
    private val sessionManager: PsstPttSessionManager,
    private val registry: PsstPttRoomRegistry,
    private val lastConnection: PsstPttLastConnection,
    private val matrixClientProvider: MatrixClientProvider,
    private val nicknameReader: PsstNicknameReader,
    private val deepLinkCreator: DeepLinkCreator,
) : PsstPttPushWake {
    override suspend fun onWake(sessionId: SessionId, pushRoomId: String, markerRoomId: String?, sender: String?, isInvite: Boolean) {
        val kind = if (isInvite) "invite" else "wake"
        // the marker's room first: it names the walkie room, the push's room_id may be the PTT room
        val rooms = listOfNotNull(markerRoomId, pushRoomId).distinct()
        val parentId = resolveParent(rooms)
        val running = sessionManager.state.value
        if (running != null &&
            running.sessionId == sessionId &&
            running.connection != PsstPttSessionState.Connection.FAILED &&
            (running.parentRoomId.value == parentId || running.pttRoomId?.value in rooms)
        ) {
            log("walkie $kind: this walkie-talkie is connected, ignored")
            return
        }
        if (parentId == null) {
            log("walkie $kind: walkie-talkie room not known on this device, ignored")
            return
        }
        val last = lastConnection.get()
        val wasConnected = last != null && last.sessionId == sessionId.value && (last.parentRoomId == parentId || last.pttRoomId in rooms)
        val name = senderName(sessionId, RoomId(parentId), sender)
        log("walkie $kind: notification (was connected=$wasConnected)")
        show(sessionId, RoomId(parentId), name, reconnect = wasConnected)
    }

    /** The walkie room (group, channel or 1:1 walkie room) the screen opens: a known parent, or the parent of a known PTT room. */
    private fun resolveParent(rooms: List<String>): String? {
        val parents = registry.knownParents()
        rooms.firstOrNull { id -> parents.keys.any { it.value == id } }?.let { return it }
        rooms.forEach { id -> parents.entries.firstOrNull { it.value.value == id }?.let { return it.key.value } }
        // Unknown on this device (e.g. an invite to a new walkie-talkie): the marker's room is the walkie room.
        return rooms.firstOrNull { it.startsWith("!") && !registry.isPttRoomId(it) }
    }

    private suspend fun senderName(sessionId: SessionId, parentId: RoomId, sender: String?): String? {
        sender ?: return null
        if (!sender.startsWith("@")) return sender
        val userId = runCatchingExceptions { UserId(sender) }.getOrNull() ?: return null
        nicknameReader.nickname(sessionId, userId)?.takeIf { it.isNotBlank() }?.let { return it }
        val displayName = withTimeoutOrNull(NAME_TIMEOUT_MS) {
            val client = matrixClientProvider.getOrNull(sessionId) ?: return@withTimeoutOrNull null
            client.getRoom(parentId)?.use { room -> room.userDisplayName(userId).getOrNull() }
        }
        return displayName?.takeIf { it.isNotBlank() } ?: userId.extractedDisplayName
    }

    @SuppressLint("MissingPermission") // without POST_NOTIFICATIONS the notification is simply not shown
    private fun show(sessionId: SessionId, parentId: RoomId, name: String?, reconnect: Boolean) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(context.getString(R.string.psst_walkie_call_channel))
                .setVibrationEnabled(true)
                .build()
        )
        val intent = (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return).apply {
            action = Intent.ACTION_VIEW
            data = deepLinkCreator.createPsstWalkie(sessionId, parentId, connect = reconnect).toUri()
            removeCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val id = NOTIFICATION_ID_BASE + (parentId.value.hashCode() and 0xFFF) * 10
        val contentIntent = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = if (name != null) context.getString(R.string.psst_walkie_call_title, name) else context.getString(R.string.psst_walkie_call_title_unknown)
        val text = context.getString(if (reconnect) R.string.psst_walkie_call_text_reconnect else R.string.psst_walkie_call_text)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(CommonDrawables.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setTimeoutAfter(TIMEOUT_MS)
            .setContentIntent(contentIntent)
            .build()
        runCatchingExceptions { manager.notify(id, notification) }
            .onFailure { log("walkie notification not posted: ${it::class.simpleName}") }
    }

    private fun log(message: String) {
        Log.i("PsstPush", message)
    }

    private companion object {
        const val CHANNEL_ID = "psst_walkie_call"

        /** Ends in 7: never one of NotificationIdProvider's ids (offset × 10 + -1…3, 4 + type × 10), nor the walkie service (…8). */
        const val NOTIFICATION_ID_BASE = 0x5056 * 10 + 7
        const val TIMEOUT_MS = 10 * 60 * 1000L
        const val NAME_TIMEOUT_MS = 3_000L
    }
}
