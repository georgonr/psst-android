/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.location.impl.live.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import io.element.android.features.location.impl.R
import io.element.android.libraries.core.meta.BuildMeta
import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId

@Inject
class LiveLocationSharingNotificationCreator(
    @ApplicationContext private val context: Context,
    private val buildMeta: BuildMeta,
    // PSST (D97): tapping the notification opens the room in which the share runs
    private val deepLinkCreator: DeepLinkCreator,
) {
    companion object {
        const val CHANNEL_ID = "LIVE_LOCATION_SHARING"
        private const val REQUEST_CODE = 0x4C4C // "LL"
    }

    fun createNotification(share: Pair<SessionId, RoomId>? = null): Notification {
        if (supportNotificationChannels()) {
            ensureChannelExists()
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(context.getString(R.string.live_location_sharing_foreground_service_title_android, buildMeta.applicationName))
            .setContentText(context.getString(R.string.live_location_sharing_foreground_service_message_android))
            .setOngoing(true)
            .setContentIntent(openIntent(share))
            .build()
    }

    /**
     * PSST (D97): the app's main activity with the room deep link (the same intent message notifications use), or just
     * the app when no room is known.
     */
    private fun openIntent(share: Pair<SessionId, RoomId>?): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        if (share != null) {
            intent.action = Intent.ACTION_VIEW
            intent.data = deepLinkCreator.create(share.first, share.second, null, null).toUri()
            intent.removeCategory(Intent.CATEGORY_LAUNCHER)
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun ensureChannelExists() {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (notificationManager.getNotificationChannel(CHANNEL_ID) == null) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.live_location_sharing_foreground_service_channel_title_android)
                        .ifEmpty { "Live Location Sharing" },
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
    private fun supportNotificationChannels() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
}
