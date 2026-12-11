/*
 * PSST (A-PUSH)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import java.security.SecureRandom

class InMemoryPsstPushStore : PsstPushStore {
    val topics = mutableMapOf<String, String>()
    val active = mutableSetOf<String>()
    val registered = mutableMapOf<String, Pair<String?, String?>>()
    private val handled = mutableListOf<String>()

    override fun topic(clientSecret: String) = topics[clientSecret]
    override fun getOrCreateTopic(clientSecret: String) = topics.getOrPut(clientSecret) { SharedPreferencesPsstPushStore.newTopic(SecureRandom()) }
    override fun clientSecretForTopic(topic: String) = topics.entries.firstOrNull { it.value == topic }?.key
    override fun activeTopics() = active.mapNotNull { topics[it] }.sorted()
    override fun isActive(clientSecret: String) = clientSecret in active
    override fun setActive(clientSecret: String, active: Boolean) {
        if (active) this.active.add(clientSecret) else this.active.remove(clientSecret)
    }
    override fun registeredPushKey(clientSecret: String) = registered[clientSecret]?.first
    override fun registeredGateway(clientSecret: String) = registered[clientSecret]?.second
    override fun setRegistered(clientSecret: String, pushKey: String?, gateway: String?) {
        registered[clientSecret] = pushKey to gateway
    }
    override fun remove(clientSecret: String) {
        active.remove(clientSecret)
        topics.remove(clientSecret)
        registered.remove(clientSecret)
    }
    override var lastMessageId: String? = null
    override var lastStreamEventAt: Long = 0L
    override var connectedAt: Long = 0L
    override fun markHandled(id: String): Boolean = if (id in handled) false else handled.add(id)
}
