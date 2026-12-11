/*
 * PSST (A-PUSH): what psst push keeps: the topic of each account (by its push client secret, generated once and
 * kept until the account is removed), which accounts use psst push now, the pusher registered on the homeserver,
 * the last ntfy message id (catch-up across reconnects and restarts) and the recently handled ids (dedupe).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.annotations.ApplicationContext
import java.security.SecureRandom

interface PsstPushStore {
    fun topic(clientSecret: String): String?
    fun getOrCreateTopic(clientSecret: String): String
    fun clientSecretForTopic(topic: String): String?

    /** The topics of the accounts that use psst push now (the stream subscribes to these). */
    fun activeTopics(): List<String>
    fun isActive(clientSecret: String): Boolean
    fun setActive(clientSecret: String, active: Boolean)

    fun registeredPushKey(clientSecret: String): String?
    fun registeredGateway(clientSecret: String): String?
    fun setRegistered(clientSecret: String, pushKey: String?, gateway: String?)

    /** Forgets everything of the account (it was removed from this device). */
    fun remove(clientSecret: String)

    var lastMessageId: String?

    /** Time of the last open / keepalive / message line of the stream (ms), 0 = never. */
    var lastStreamEventAt: Long

    /** Time the current connection was opened (ms), 0 = not connected. */
    var connectedAt: Long

    /** Records [id] as handled; false when it was handled already. */
    fun markHandled(id: String): Boolean
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SharedPreferencesPsstPushStore(
    @ApplicationContext context: Context,
) : PsstPushStore {
    private val prefs: SharedPreferences = context.getSharedPreferences("psst_push", Context.MODE_PRIVATE)
    private val random = SecureRandom()

    override fun topic(clientSecret: String): String? = prefs.getString(KEY_TOPIC + clientSecret, null)

    @Synchronized
    override fun getOrCreateTopic(clientSecret: String): String {
        topic(clientSecret)?.let { return it }
        val topic = newTopic(random)
        prefs.edit { putString(KEY_TOPIC + clientSecret, topic) }
        return topic
    }

    override fun clientSecretForTopic(topic: String): String? = prefs.all.entries
        .firstOrNull { (key, value) -> key.startsWith(KEY_TOPIC) && value == topic }
        ?.key?.removePrefix(KEY_TOPIC)

    override fun activeTopics(): List<String> = activeSecrets().mapNotNull(::topic).sorted()

    override fun isActive(clientSecret: String) = clientSecret in activeSecrets()

    @Synchronized
    override fun setActive(clientSecret: String, active: Boolean) {
        val secrets = activeSecrets().toMutableSet()
        if (active) secrets.add(clientSecret) else secrets.remove(clientSecret)
        prefs.edit { putStringSet(KEY_ACTIVE, secrets) }
    }

    private fun activeSecrets(): Set<String> = prefs.getStringSet(KEY_ACTIVE, emptySet()).orEmpty().toSet()

    override fun registeredPushKey(clientSecret: String): String? = prefs.getString(KEY_PUSHKEY + clientSecret, null)

    override fun registeredGateway(clientSecret: String): String? = prefs.getString(KEY_GATEWAY + clientSecret, null)

    override fun setRegistered(clientSecret: String, pushKey: String?, gateway: String?) {
        prefs.edit {
            putString(KEY_PUSHKEY + clientSecret, pushKey)
            putString(KEY_GATEWAY + clientSecret, gateway)
        }
    }

    @Synchronized
    override fun remove(clientSecret: String) {
        setActive(clientSecret, false)
        prefs.edit {
            remove(KEY_TOPIC + clientSecret)
            remove(KEY_PUSHKEY + clientSecret)
            remove(KEY_GATEWAY + clientSecret)
        }
    }

    override var lastMessageId: String?
        get() = prefs.getString(KEY_LAST_ID, null)
        set(value) = prefs.edit { putString(KEY_LAST_ID, value) }

    override var lastStreamEventAt: Long
        get() = prefs.getLong(KEY_LAST_EVENT_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_LAST_EVENT_AT, value) }

    override var connectedAt: Long
        get() = prefs.getLong(KEY_CONNECTED_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_CONNECTED_AT, value) }

    @Synchronized
    override fun markHandled(id: String): Boolean {
        val ids = prefs.getString(KEY_HANDLED, "").orEmpty().split(',').filter { it.isNotEmpty() }
        if (id in ids) return false
        prefs.edit { putString(KEY_HANDLED, (ids + id).takeLast(MAX_HANDLED).joinToString(",")) }
        return true
    }

    companion object {
        private const val KEY_TOPIC = "topic|"
        private const val KEY_PUSHKEY = "pushkey|"
        private const val KEY_GATEWAY = "gateway|"
        private const val KEY_ACTIVE = "active"
        private const val KEY_LAST_ID = "last_id"
        private const val KEY_LAST_EVENT_AT = "last_event_at"
        private const val KEY_CONNECTED_AT = "connected_at"
        private const val KEY_HANDLED = "handled"
        private const val MAX_HANDLED = 200
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

        /** "up" + 32 random [A-Za-z0-9] (SecureRandom). */
        fun newTopic(random: SecureRandom): String = PsstPushConfig.TOPIC_PREFIX + buildString {
            repeat(PsstPushConfig.TOPIC_RANDOM_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        }
    }
}
