/*
 * PSST (A-PUSH): troubleshoot — the homeserver has this device's psst push pusher with the current endpoint
 * (GET /_matrix/client/v3/pushers: pushkey {PUSH_BASE}/{topic}, data.url = the gateway). Quick fix: register again.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush.troubleshoot

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesIntoSet
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.room.psst.PsstCredentialsProvider
import io.element.android.libraries.push.api.PushService
import io.element.android.libraries.pushproviders.api.Config
import io.element.android.libraries.pushproviders.psstpush.PsstPushConfig
import io.element.android.libraries.pushproviders.psstpush.R
import io.element.android.libraries.troubleshoot.api.test.NotificationTroubleshootNavigator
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

/** The pushers of the account on the homeserver: (pushkey, data.url) pairs. */
fun interface PsstPushersReader {
    suspend fun read(): Result<List<Pair<String, String?>>>
}

@ContributesBinding(SessionScope::class)
class DefaultPsstPushersReader(
    private val matrixClient: MatrixClient,
    private val credentialsProvider: PsstCredentialsProvider,
) : PsstPushersReader {
    override suspend fun read(): Result<List<Pair<String, String?>>> = withContext(Dispatchers.IO) {
        runCatchingExceptions {
            val credentials = credentialsProvider.credentials(matrixClient) ?: error("no session")
            val connection = URL(credentials.homeserverUrl.trimEnd('/') + "/_matrix/client/v3/pushers").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Authorization", "Bearer ${credentials.accessToken}")
                val code = connection.responseCode
                check(code in 200..299) { "HTTP $code" }
                parse(connection.inputStream.bufferedReader().use { it.readText() })
            } finally {
                connection.disconnect()
            }
        }
    }

    companion object {
        fun parse(body: String): List<Pair<String, String?>> {
            val pushers = (Json.parseToJsonElement(body) as? JsonObject)?.get("pushers") as? JsonArray ?: return emptyList()
            return pushers.mapNotNull { element ->
                val pusher = element as? JsonObject ?: return@mapNotNull null
                val pushKey = (pusher["pushkey"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val url = ((pusher["data"] as? JsonObject)?.get("url") as? JsonPrimitive)?.content
                pushKey to url
            }
        }

        fun isRegistered(pushers: List<Pair<String, String?>>, config: Config): Boolean =
            pushers.any { (pushKey, url) -> pushKey == config.pushKey && url == config.url }
    }
}

@ContributesIntoSet(SessionScope::class)
class PsstPushPusherTest(
    private val matrixClient: MatrixClient,
    private val pushService: PushService,
    private val pushersReader: PsstPushersReader,
    private val stringProvider: StringProvider,
) : NotificationTroubleshootTest {
    override val order = 460
    private val delegate = NotificationTroubleshootTestDelegate(
        defaultName = stringProvider.getString(R.string.psst_push_test_pusher_title),
        defaultDescription = stringProvider.getString(R.string.psst_push_test_pusher_description),
        visibleWhenIdle = false,
        hasQuickFix = true,
        fakeDelay = NotificationTroubleshootTestDelegate.SHORT_DELAY,
    )
    override val state: StateFlow<NotificationTroubleshootTestState> = delegate.state

    override fun isRelevant(data: TestFilterData): Boolean = data.currentPushProviderName == PsstPushConfig.NAME

    override suspend fun run(coroutineScope: CoroutineScope) {
        delegate.start()
        val config = pushService.getCurrentPushProvider(matrixClient.sessionId)?.getPushConfig(matrixClient.sessionId)
        if (config == null) {
            delegate.updateState(
                description = stringProvider.getString(R.string.psst_push_test_pusher_failure),
                status = NotificationTroubleshootTestState.Status.Failure(hasQuickFix = true),
            )
            return
        }
        pushersReader.read().fold(
            onSuccess = { pushers ->
                if (DefaultPsstPushersReader.isRegistered(pushers, config)) {
                    delegate.updateState(
                        description = stringProvider.getString(R.string.psst_push_test_pusher_success),
                        status = NotificationTroubleshootTestState.Status.Success,
                    )
                } else {
                    delegate.updateState(
                        description = stringProvider.getString(R.string.psst_push_test_pusher_failure),
                        status = NotificationTroubleshootTestState.Status.Failure(hasQuickFix = true),
                    )
                }
            },
            onFailure = {
                delegate.updateState(
                    description = stringProvider.getString(R.string.psst_push_test_pusher_error, it.message.orEmpty()),
                    status = NotificationTroubleshootTestState.Status.Failure(),
                )
            },
        )
    }

    override suspend fun quickFix(coroutineScope: CoroutineScope, navigator: NotificationTroubleshootNavigator) {
        delegate.start()
        pushService.ensurePusherIsRegistered(matrixClient)
        run(coroutineScope)
    }

    override suspend fun reset() = delegate.reset()
}
