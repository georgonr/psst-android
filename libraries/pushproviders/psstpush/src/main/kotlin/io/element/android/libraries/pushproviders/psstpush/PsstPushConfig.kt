/*
 * PSST (A-PUSH): psst push — the server contract (psst server D156).
 *
 *  - stream:  GET  {PUSH_BASE}/{topic}/json?since=<last ntfy id | unix time | 10m>  (ntfy JSON lines: open, keepalive
 *             every 45 s, message — `message` is the exact Matrix push-gateway body, as a UnifiedPush distributor
 *             would deliver it)
 *  - pusher:  kind http, pushkey = {PUSH_BASE}/{topic}, data.url = {GATEWAY_URL} (https://psst.pro/_matrix/push/v1/notify:
 *             Synapse requires exactly this path, and on chat.psst.pro it belongs to Sygnal),
 *             format event_id_only, app_id = the same as the FCM pusher (BuildConfig.PUSHER_APP_ID, eu.macet.psst)
 *  - topic:   "up" + 32 random [A-Za-z0-9] per installation and account
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

object PsstPushConfig {
    /** The single place of the base URL (may later become https://push.psst.pro). */
    const val PUSH_BASE: String = "https://chat.psst.pro/_psst/up"

    /** The Matrix push gateway (psst-wake → ntfy). Synapse accepts only the path /_matrix/push/v1/notify. */
    const val GATEWAY_URL: String = "https://psst.pro/_matrix/push/v1/notify"

    /** The push provider name; also stored as the current provider of a session, so it must never change. */
    const val NAME = "psst push"

    /** After Firebase (0): with Google Play services FCM is chosen automatically, without them psst push. */
    const val INDEX = 1

    const val DISTRIBUTOR_VALUE = "psst-push"

    const val TOPIC_PREFIX = "up"
    const val TOPIC_RANDOM_LENGTH = 32

    /** First connection without any known message: what ntfy keeps of the last 10 minutes. */
    const val FIRST_SINCE = "10m"

    /** The stream counts as connected when an open / keepalive / message arrived this recently (keepalive: 45 s). */
    const val CONNECTED_WITHIN_MS = 2 * 60 * 1000L

    fun gatewayUrl() = GATEWAY_URL

    fun pushKey(topic: String, base: String = PUSH_BASE) = "$base/$topic"

    fun isValidTopic(topic: String) = topic.length in 12..66 && topic.startsWith(TOPIC_PREFIX) && topic.all { it.isLetterOrDigit() && it.code < 128 }
}
