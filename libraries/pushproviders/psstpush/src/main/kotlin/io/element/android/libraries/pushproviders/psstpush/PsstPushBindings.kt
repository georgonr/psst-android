/*
 * PSST (A-PUSH)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo

@ContributesTo(AppScope::class)
interface PsstPushBindings {
    fun inject(service: PsstPushService)
    fun inject(receiver: PsstPushBootReceiver)
}
