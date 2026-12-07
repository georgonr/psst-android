/*
 * PSST (R-2701, F): injection into the walkie-talkie foreground service.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.di

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import io.element.android.features.psstptt.impl.PsstPttForegroundService

@ContributesTo(AppScope::class)
interface PsstPttBindings {
    fun inject(service: PsstPttForegroundService)
}
