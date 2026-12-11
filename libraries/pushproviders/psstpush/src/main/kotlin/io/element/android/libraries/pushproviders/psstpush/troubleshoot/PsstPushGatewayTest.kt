/*
 * PSST (A-PUSH): troubleshoot — GET {PUSH_BASE}/_matrix/push/v1/notify answers {"unifiedpush":{"gateway":"matrix"}}.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush.troubleshoot

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesIntoSet
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.pushproviders.psstpush.PsstPushConfig
import io.element.android.libraries.pushproviders.psstpush.R
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootTest
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootTestDelegate
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootTestState
import io.element.android.libraries.troubleshoot.api.test.TestFilterData
import io.element.android.services.toolbox.api.strings.StringProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** GET of the gateway; true when it is a Matrix (UnifiedPush) gateway. */
fun interface PsstPushGatewayCheck {
    suspend fun check(url: String): Result<Boolean>
}

@ContributesBinding(AppScope::class)
class DefaultPsstPushGatewayCheck : PsstPushGatewayCheck {
    override suspend fun check(url: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatchingExceptions {
            val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                isMatrixGateway(response.body.string())
            }
        }
    }

    companion object {
        fun isMatrixGateway(body: String): Boolean {
            val root = Json.parseToJsonElement(body) as? JsonObject
            val gateway = (root?.get("unifiedpush") as? JsonObject)?.get("gateway") as? JsonPrimitive
            return gateway?.content == "matrix"
        }
    }
}

@ContributesIntoSet(SessionScope::class)
class PsstPushGatewayTest(
    private val stringProvider: StringProvider,
    private val gatewayCheck: PsstPushGatewayCheck,
) : NotificationTroubleshootTest {
    override val order = 450
    private val delegate = NotificationTroubleshootTestDelegate(
        defaultName = stringProvider.getString(R.string.psst_push_test_gateway_title),
        defaultDescription = stringProvider.getString(R.string.psst_push_test_gateway_description),
        visibleWhenIdle = false,
        fakeDelay = NotificationTroubleshootTestDelegate.SHORT_DELAY,
    )
    override val state: StateFlow<NotificationTroubleshootTestState> = delegate.state

    override fun isRelevant(data: TestFilterData): Boolean = data.currentPushProviderName == PsstPushConfig.NAME

    override suspend fun run(coroutineScope: CoroutineScope) {
        delegate.start()
        val url = PsstPushConfig.gatewayUrl()
        gatewayCheck.check(url).fold(
            onSuccess = { isMatrix ->
                if (isMatrix) {
                    delegate.updateState(
                        description = stringProvider.getString(R.string.psst_push_test_gateway_success),
                        status = NotificationTroubleshootTestState.Status.Success,
                    )
                } else {
                    delegate.updateState(
                        description = stringProvider.getString(R.string.psst_push_test_gateway_failure, url),
                        status = NotificationTroubleshootTestState.Status.Failure(),
                    )
                }
            },
            onFailure = {
                delegate.updateState(
                    description = stringProvider.getString(R.string.psst_push_test_gateway_failure, it.message.orEmpty()),
                    status = NotificationTroubleshootTestState.Status.Failure(),
                )
            },
        )
    }

    override suspend fun reset() = delegate.reset()
}
