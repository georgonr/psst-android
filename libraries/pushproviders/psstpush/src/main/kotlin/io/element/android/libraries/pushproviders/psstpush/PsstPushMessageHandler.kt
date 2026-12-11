/*
 * PSST (A-PUSH): a message of the psst push stream goes the same way as a Firebase / UnifiedPush message:
 * PushHandler (notifications, incoming call ring, verification and walkie-talkie wakes), with a short wake lock and
 * the fetch foreground service as VectorUnifiedPushMessagingReceiver does.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import android.content.Context
import android.os.PowerManager
import dev.zacsweers.metro.Inject
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.push.api.push.FetchPushForegroundServiceManager
import io.element.android.libraries.pushproviders.api.PushHandler

@Inject
class PsstPushMessageHandler(
    @ApplicationContext private val context: Context,
    private val store: PsstPushStore,
    private val parser: PsstPushParser,
    private val pushHandler: PushHandler,
    private val fetchPushForegroundServiceManager: FetchPushForegroundServiceManager,
) {
    suspend fun handle(topic: String, body: String) {
        val clientSecret = store.clientSecretForTopic(topic)
        if (clientSecret == null) {
            PsstPushLog.w("push for an unknown topic ${PsstPushLog.shortTopic(topic)}, ignored")
            return
        }
        val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "psst:push")
            ?.apply { acquire(WAKE_LOCK_MS) }
        try {
            fetchPushForegroundServiceManager.start()
            val providerInfo = "${PsstPushConfig.NAME} - ${PsstPushLog.shortTopic(topic)}"
            val pushData = parser.parse(body, clientSecret)
            if (pushData == null) {
                PsstPushLog.w("invalid push data")
                pushHandler.handleInvalid(providerInfo = providerInfo, data = body)
                fetchPushForegroundServiceManager.stop()
            } else {
                PsstPushLog.i("push room=${pushData.roomId.value.take(8)}… event=${pushData.eventId.value.take(12)}…")
                val handled = pushHandler.handle(pushData = pushData, providerInfo = providerInfo)
                if (!handled) fetchPushForegroundServiceManager.stop()
            }
        } finally {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    private companion object {
        const val WAKE_LOCK_MS = 30_000L
    }
}
