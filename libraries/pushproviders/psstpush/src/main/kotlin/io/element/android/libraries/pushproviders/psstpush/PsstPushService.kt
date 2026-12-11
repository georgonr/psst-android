/*
 * PSST (A-PUSH): the foreground service that keeps the psst push stream open while an account uses psst push.
 * Type remoteMessaging (Android 14+; not dataSync, which has a daily limit on Android 15+), a silent low-importance
 * notification „Spojenie pre upozornenia“ / "Notification connection". Sticky: the system restarts it after a kill.
 * Network-aware: reconnects at once when the default network comes back or changes.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import dev.zacsweers.metro.Inject
import io.element.android.libraries.architecture.bindings
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.designsystem.utils.CommonDrawables
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class PsstPushService : Service() {
    companion object {
        const val ACTION_SYNC = "io.element.android.libraries.pushproviders.psstpush.SYNC"
        const val CHANNEL_ID = "psst_push_connection"

        /** Ends in 9: never one of NotificationIdProvider's ids (offset × 10 + -1…3, 4 + type × 10), nor the walkie (…8). */
        private const val NOTIFICATION_ID = 0x5055 * 10 + 9
    }

    @Inject lateinit var store: PsstPushStore
    @Inject lateinit var messageHandler: PsstPushMessageHandler

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var stream: PsstPushStream? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        bindings<PsstPushBindings>().inject(this)
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.psst_push_channel_name))
                .setDescription(getString(R.string.psst_push_channel_description))
                .setShowBadge(false)
                .setVibrationEnabled(false)
                .setSound(null, null)
                .build()
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        val started = runCatchingExceptions { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type) }
            .onFailure { PsstPushLog.w("foreground service not allowed", it) }
            .isSuccess
        if (!started) {
            stopSelf()
            return
        }
        PsstPushLog.i("stream service started")
        val stream = PsstPushStream(store = store, onMessage = messageHandler::handle)
        this.stream = stream
        registerNetworkCallback(stream)
        scope.launch { stream.run() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (store.activeTopics().isEmpty()) {
            PsstPushLog.i("no account uses psst push, stream service stops")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SYNC) stream?.kick()
        return START_STICKY
    }

    override fun onDestroy() {
        PsstPushLog.i("stream service stopped")
        networkCallback?.let { callback ->
            runCatchingExceptions { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        stream?.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun registerNetworkCallback(stream: PsstPushStream) {
        val connectivityManager = getSystemService(ConnectivityManager::class.java) ?: return
        stream.onNetworkAvailable(connectivityManager.activeNetwork != null)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = connectivityManager.activeNetwork

            override fun onAvailable(network: Network) {
                if (network != current) {
                    current = network
                    PsstPushLog.i("network available, reconnecting")
                    stream.onNetworkAvailable(true)
                }
            }

            override fun onLost(network: Network) {
                if (network == current) {
                    current = null
                    PsstPushLog.i("network lost")
                    stream.onNetworkAvailable(false)
                }
            }
        }
        runCatchingExceptions { connectivityManager.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
            .onFailure { PsstPushLog.w("network callback not registered", it) }
    }

    private fun notification(): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launch?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(CommonDrawables.ic_notification)
            .setContentTitle(getString(R.string.psst_push_notification_title))
            .setContentText(getString(R.string.psst_push_notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
            .build()
    }
}
