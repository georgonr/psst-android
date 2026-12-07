/*
 * PSST (R-2701, F): the foreground service of type microphone while connected to a walkie-talkie, so it keeps sending
 * and receiving in the background and with the screen locked. Its ongoing notification reads
 * „Vysielačka aktívna – <miestnosť>“, with the actions „Hovoriť“ (start / stop transmitting) and „Odpojiť“; tapping it
 * opens the group or channel. A partial wake lock keeps the CPU awake for the audio while connected.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import io.element.android.features.psstptt.api.PsstPttSessionManager
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.features.psstptt.api.R
import io.element.android.features.psstptt.impl.di.PsstPttBindings
import io.element.android.libraries.architecture.bindings
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.deeplink.api.DeepLinkCreator
import io.element.android.libraries.designsystem.utils.CommonDrawables
import io.element.android.libraries.di.annotations.AppCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import timber.log.Timber

class PsstPttForegroundService : Service() {
    companion object {
        private const val ACTION_TALK = "io.element.android.features.psstptt.TALK"
        private const val ACTION_DISCONNECT = "io.element.android.features.psstptt.DISCONNECT"
        private const val CHANNEL_ID = "psst_ptt_channel"

        /** Ends in 8: never one of NotificationIdProvider's ids (offset × 10 + -1…3, 4 + type × 10). */
        private const val NOTIFICATION_ID = 0x5054 * 10 + 8

        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Timber.w("PSST: no microphone permission, the walkie-talkie service does not start")
                return
            }
            runCatchingExceptions { ContextCompat.startForegroundService(context, Intent(context, PsstPttForegroundService::class.java)) }
                .onFailure { Timber.e(it, "PSST: walkie-talkie service not started") }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PsstPttForegroundService::class.java))
        }
    }

    @Inject lateinit var sessionManager: PsstPttSessionManager
    @Inject lateinit var deepLinkCreator: DeepLinkCreator

    @AppCoroutineScope
    @Inject lateinit var appCoroutineScope: CoroutineScope

    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout") // released when the walkie-talkie disconnects
    override fun onCreate() {
        super.onCreate()
        bindings<PsstPttBindings>().inject(this)
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.psst_ptt_notification_channel))
                .build()
        )
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        runCatchingExceptions {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(sessionManager.state.value), serviceType)
        }.onFailure {
            Timber.e(it, "PSST: walkie-talkie foreground service failed")
            sessionManager.disconnect()
            stopSelf()
            return
        }
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "psst:walkie-talkie")
            .apply { acquire() }
        job = sessionManager.state
            .map { state -> state?.let { Triple(it.roomName, it.connection, it.floor.let { f -> if (f is PsstPttSessionState.Floor.Transmitting) null else f }) to it.isTransmitting } }
            .distinctUntilChanged()
            .onEach { key -> if (key == null) stopSelf() else update(sessionManager.state.value) }
            .launchIn(appCoroutineScope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TALK -> sessionManager.toggleTalk()
            ACTION_DISCONNECT -> sessionManager.disconnect()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    @SuppressLint("MissingPermission") // without POST_NOTIFICATIONS the update is simply not shown
    private fun update(state: PsstPttSessionState?) {
        runCatchingExceptions { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification(state)) }
    }

    private fun notification(state: PsstPttSessionState?): Notification {
        val roomName = state?.roomName.orEmpty()
        val text = when (val floor = state?.floor) {
            is PsstPttSessionState.Floor.Transmitting -> getString(R.string.psst_ptt_transmitting)
            is PsstPttSessionState.Floor.Receiving -> getString(R.string.psst_ptt_speaking, floor.name)
            is PsstPttSessionState.Floor.Busy -> getString(R.string.psst_ptt_speaking, floor.name)
            else -> getString(R.string.psst_ptt_notification_idle)
        }
        val talkLabel = if (state?.isTransmitting == true) R.string.psst_ptt_stop_talking else R.string.psst_ptt_talk
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(CommonDrawables.ic_notification)
            .setContentTitle(getString(R.string.psst_ptt_notification_title, roomName))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent(state))
            .addAction(0, getString(talkLabel), serviceIntent(ACTION_TALK, 1))
            .addAction(0, getString(R.string.psst_ptt_leave), serviceIntent(ACTION_DISCONNECT, 2))
            .build()
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, PsstPttForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** The group or channel of the walkie-talkie (the same deep link message notifications use). */
    private fun openIntent(state: PsstPttSessionState?): PendingIntent? {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        if (state != null) {
            intent.action = Intent.ACTION_VIEW
            intent.data = deepLinkCreator.create(state.sessionId, state.parentRoomId, null, null).toUri()
            intent.removeCategory(Intent.CATEGORY_LAUNCHER)
        }
        return PendingIntent.getActivity(this, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
