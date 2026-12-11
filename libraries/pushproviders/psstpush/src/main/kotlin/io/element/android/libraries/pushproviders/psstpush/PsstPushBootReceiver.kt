/*
 * PSST (A-PUSH): BOOT_COMPLETED and MY_PACKAGE_REPLACED start the psst push stream again (allowed to start a
 * remoteMessaging foreground service from these broadcasts).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.zacsweers.metro.Inject
import io.element.android.libraries.architecture.bindings

class PsstPushBootReceiver : BroadcastReceiver() {
    @Inject lateinit var controller: PsstPushController

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        context.applicationContext.bindings<PsstPushBindings>().inject(this)
        PsstPushLog.i("${intent.action?.substringAfterLast('.')}: starting the stream if psst push is in use")
        controller.sync()
    }
}
