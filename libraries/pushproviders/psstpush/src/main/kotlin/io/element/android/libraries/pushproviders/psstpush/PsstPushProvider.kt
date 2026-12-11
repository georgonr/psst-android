/*
 * PSST (A-PUSH): psst push as a push provider next to Firebase. Registers the Matrix pusher
 * (pushkey {PUSH_BASE}/{topic}, gateway {PUSH_BASE}/_matrix/push/v1/notify, the app_id of the FCM pusher via the
 * shared PusherSubscriber) and keeps the stream service running while an account uses it. Switching FCM ↔ psst push
 * goes through DefaultPushService.registerWith, which removes the old provider's pusher first.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.pushproviders.api.Config
import io.element.android.libraries.pushproviders.api.Distributor
import io.element.android.libraries.pushproviders.api.PushProvider
import io.element.android.libraries.pushproviders.api.PusherSubscriber
import io.element.android.libraries.pushstore.api.clientsecret.PushClientSecret
import io.element.android.services.toolbox.api.strings.StringProvider

@ContributesIntoSet(AppScope::class)
class PsstPushProvider(
    private val store: PsstPushStore,
    private val pusherSubscriber: PusherSubscriber,
    private val pushClientSecret: PushClientSecret,
    private val controller: PsstPushController,
    private val stringProvider: StringProvider,
) : PushProvider {
    override val index = PsstPushConfig.INDEX
    override val name = PsstPushConfig.NAME
    override val supportMultipleDistributors = false

    private fun distributor() = Distributor(
        value = PsstPushConfig.DISTRIBUTOR_VALUE,
        name = stringProvider.getString(R.string.psst_push_distributor_name),
    )

    /** Always available: needs nothing but the network. */
    override fun getDistributors(): List<Distributor> = listOf(distributor())

    override suspend fun registerWith(matrixClient: MatrixClient, distributor: Distributor): Result<Unit> {
        val clientSecret = pushClientSecret.getSecretForUser(matrixClient.sessionId)
        val topic = store.getOrCreateTopic(clientSecret)
        val pushKey = PsstPushConfig.pushKey(topic)
        val gateway = PsstPushConfig.gatewayUrl()
        // The base URL changed since the last registration (e.g. push.psst.pro): remove the old pusher.
        val oldPushKey = store.registeredPushKey(clientSecret)
        if (oldPushKey != null && oldPushKey != pushKey) {
            pusherSubscriber.unregisterPusher(matrixClient, oldPushKey, store.registeredGateway(clientSecret) ?: gateway)
                .onFailure { PsstPushLog.w("old pusher not removed", it) }
        }
        store.setActive(clientSecret, true)
        controller.sync()
        PsstPushLog.i("registering pusher topic=${PsstPushLog.shortTopic(topic)}")
        return pusherSubscriber.registerPusher(matrixClient, pushKey, gateway)
            .onSuccess {
                store.setRegistered(clientSecret, pushKey, gateway)
                PsstPushLog.i("pusher registered topic=${PsstPushLog.shortTopic(topic)}")
            }
            .onFailure { PsstPushLog.w("pusher registration failed", it) }
    }

    override suspend fun getCurrentDistributorValue(sessionId: SessionId): String = PsstPushConfig.DISTRIBUTOR_VALUE

    override suspend fun getCurrentDistributor(sessionId: SessionId): Distributor = distributor()

    override suspend fun unregister(matrixClient: MatrixClient): Result<Unit> {
        val clientSecret = pushClientSecret.getSecretForUser(matrixClient.sessionId)
        val pushKey = store.registeredPushKey(clientSecret) ?: store.topic(clientSecret)?.let { PsstPushConfig.pushKey(it) }
        val result = if (pushKey == null) {
            Result.success(Unit)
        } else {
            pusherSubscriber.unregisterPusher(matrixClient, pushKey, store.registeredGateway(clientSecret) ?: PsstPushConfig.gatewayUrl())
        }
        return result.onSuccess {
            PsstPushLog.i("pusher removed, psst push off for this account")
            store.setRegistered(clientSecret, null, null)
            store.setActive(clientSecret, false)
            controller.sync()
        }
    }

    override suspend fun onSessionDeleted(sessionId: SessionId) {
        val clientSecret = pushClientSecret.getSecretForUser(sessionId)
        store.remove(clientSecret)
        controller.sync()
    }

    override suspend fun getPushConfig(sessionId: SessionId): Config? {
        val clientSecret = pushClientSecret.getSecretForUser(sessionId)
        val topic = store.topic(clientSecret) ?: return null
        return Config(url = PsstPushConfig.gatewayUrl(), pushKey = PsstPushConfig.pushKey(topic))
    }

    override fun canRotateToken(): Boolean = false
}
