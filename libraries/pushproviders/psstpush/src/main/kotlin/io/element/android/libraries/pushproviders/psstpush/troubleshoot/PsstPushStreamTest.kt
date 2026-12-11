/*
 * PSST (A-PUSH): troubleshoot — the psst push stream is open (a line arrived in the last 2 minutes; keepalive 45 s).
 * Quick fix: start the stream service again.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush.troubleshoot

import dev.zacsweers.metro.ContributesIntoSet
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.pushproviders.psstpush.PsstPushConfig
import io.element.android.libraries.pushproviders.psstpush.PsstPushController
import io.element.android.libraries.pushproviders.psstpush.PsstPushStore
import io.element.android.libraries.pushproviders.psstpush.R
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootNavigator
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootTest
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootTestDelegate
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootTestState
import io.element.android.libraries.troubleshoot.api.test.TestFilterData
import io.element.android.services.toolbox.api.strings.StringProvider
import io.element.android.services.toolbox.api.systemclock.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

@ContributesIntoSet(SessionScope::class)
class PsstPushStreamTest(
    private val store: PsstPushStore,
    private val controller: PsstPushController,
    private val clock: SystemClock,
    private val stringProvider: StringProvider,
) : NotificationTroubleshootTest {
    override val order = 310
    private val delegate = NotificationTroubleshootTestDelegate(
        defaultName = stringProvider.getString(R.string.psst_push_test_stream_title),
        defaultDescription = stringProvider.getString(R.string.psst_push_test_stream_description),
        visibleWhenIdle = false,
        hasQuickFix = true,
        fakeDelay = NotificationTroubleshootTestDelegate.SHORT_DELAY,
    )
    override val state: StateFlow<NotificationTroubleshootTestState> = delegate.state

    override fun isRelevant(data: TestFilterData): Boolean = data.currentPushProviderName == PsstPushConfig.NAME

    override suspend fun run(coroutineScope: CoroutineScope) {
        delegate.start()
        val now = clock.epochMillis()
        val connected = store.connectedAt > 0L && now - store.lastStreamEventAt < PsstPushConfig.CONNECTED_WITHIN_MS
        if (connected) {
            delegate.updateState(
                description = stringProvider.getString(R.string.psst_push_test_stream_success),
                status = NotificationTroubleshootTestState.Status.Success,
            )
        } else {
            delegate.updateState(
                description = stringProvider.getString(R.string.psst_push_test_stream_failure),
                status = NotificationTroubleshootTestState.Status.Failure(hasQuickFix = true),
            )
        }
    }

    override suspend fun quickFix(coroutineScope: CoroutineScope, navigator: NotificationTroubleshootNavigator) {
        delegate.start()
        controller.sync()
        // give the stream a moment to open
        repeat(QUICK_FIX_WAIT_STEPS) {
            if (store.connectedAt > 0L) return@repeat
            delay(500)
        }
        run(coroutineScope)
    }

    override suspend fun reset() = delegate.reset()

    private companion object {
        const val QUICK_FIX_WAIT_STEPS = 20
    }
}
