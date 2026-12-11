/*
 * PSST (A-PUSH): starts the stream service while an account uses psst push and stops it when none does. Called at
 * pusher registration (every app start / login, via PushService.ensurePusherIsRegistered), on BOOT_COMPLETED and
 * MY_PACKAGE_REPLACED, and when an account switches provider or is removed.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.di.annotations.ApplicationContext

interface PsstPushController {
    /** Runs the service (and makes it re-read the topics) when psst push is in use, stops it otherwise. */
    fun sync()
}

@ContributesBinding(AppScope::class)
class DefaultPsstPushController(
    @ApplicationContext private val context: Context,
    private val store: PsstPushStore,
) : PsstPushController {
    override fun sync() {
        if (store.activeTopics().isEmpty()) {
            context.stopService(Intent(context, PsstPushService::class.java))
            return
        }
        val intent = Intent(context, PsstPushService::class.java).setAction(PsstPushService.ACTION_SYNC)
        runCatchingExceptions { ContextCompat.startForegroundService(context, intent) }
            // Android 12+ refuses a foreground service started from the background; the next app start, boot or
            // sticky restart starts it.
            .onFailure { PsstPushLog.w("stream service not started now", it) }
    }
}
