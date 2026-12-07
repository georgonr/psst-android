/*
 * PSST (R-2701, B1): the welcome message of a group, channel or community (the community's lives in its announcements
 * channel).
 *
 *   timeline eu.macet.psst.welcome (encrypted: sent with sendEvent in an E2EE room)
 *            {"body":"<text>","version":1}, a re-post {"body":"<text>","repost_of":"$orig","version":1}
 *   state    eu.macet.psst.welcome, state key ""
 *            {"enabled":true,"event_id":"$orig","version":1} / off {"enabled":false,"version":1}
 *
 * The state carries only a flag and an ID; the text stays end-to-end encrypted. Megolm keys from before a join are not
 * shared with the new member, so devices of members with PL ≥ 50 re-post the welcome after joins (no bot, no server
 * process): at most one re-post per room per 10 minutes per device, after a random 5–60 s wait and a re-check.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

object PsstWelcomeEventType {
    const val WELCOME = "eu.macet.psst.welcome"
}

/** The encrypted timeline event. */
data class PsstWelcomeMessage(
    val body: String,
    val repostOf: String? = null,
    val version: Int = CURRENT_VERSION,
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("body", body)
            repostOf?.let { put("repost_of", it) }
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        const val CURRENT_VERSION = 1

        /** Max length of the text, in characters. */
        const val MAX_LENGTH = 1000

        /** The text as it is sent: trimmed, at most [MAX_LENGTH] characters; null when empty. */
        fun normalizedBody(text: String): String? = text.trim().prefixCodePoints(MAX_LENGTH).trim().ifEmpty { null }

        fun fromContent(content: JsonObject): PsstWelcomeMessage? {
            val version = PsstJson.int(content["version"])?.takeIf { it >= 1 } ?: return null
            val body = PsstJson.str(content["body"])?.takeIf { it.isNotBlank() } ?: return null
            return PsstWelcomeMessage(body = body, repostOf = PsstJson.str(content["repost_of"])?.takeIf { it.startsWith("$") }, version = version)
        }

        fun fromJson(json: String?): PsstWelcomeMessage? = PsstJson.obj(json)?.let(::fromContent)
    }
}

/** The room state: on/off and the original event. */
data class PsstWelcomeState(
    val enabled: Boolean,
    val eventID: String? = null,
    val version: Int = PsstWelcomeMessage.CURRENT_VERSION,
) {
    val content: JsonObject
        get() = buildJsonObject {
            put("enabled", enabled)
            if (enabled) eventID?.let { put("event_id", it) }
            put("version", version)
        }

    val json: String get() = PsstJson.string(content)

    companion object {
        val OFF = PsstWelcomeState(enabled = false)

        fun fromContent(content: JsonObject): PsstWelcomeState? {
            val version = PsstJson.int(content["version"])?.takeIf { it >= 1 } ?: return null
            return PsstWelcomeState(
                enabled = PsstJson.bool(content["enabled"]) ?: false,
                eventID = PsstJson.str(content["event_id"])?.takeIf { it.startsWith("$") },
                version = version,
            )
        }

        fun fromJson(json: String?): PsstWelcomeState? = PsstJson.obj(json)?.let(::fromContent)
    }
}

/** A welcome event this device received (decrypted). Timestamps are epoch milliseconds (origin_server_ts). */
data class PsstReceivedWelcome(val eventID: String, val timestamp: Long, val body: String, val repostOf: String?)

/** When an admin's device re-posts the welcome (spec R-2701 B1). */
object PsstWelcomeRepost {
    const val MIN_DELAY_MS = 5_000L
    const val MAX_DELAY_MS = 60_000L
    const val MIN_INTERVAL_MS = 10 * 60_000L
    const val POSTER_LEVEL = 50

    /**
     * Whether the join of [joinerID] at [joinTimestamp] calls for a re-post: welcome on, this user may re-post (PL ≥ 50),
     * someone else joined after the latest welcome event this device knows of.
     */
    fun isTrigger(
        state: PsstWelcomeState?,
        ownLevel: Int,
        ownUserID: String,
        joinerID: String,
        joinTimestamp: Long,
        latestWelcomeTimestamp: Long?,
    ): Boolean {
        if (state?.enabled != true || state.eventID == null) return false
        if (ownLevel < POSTER_LEVEL || joinerID == ownUserID) return false
        return latestWelcomeTimestamp == null || joinTimestamp > latestWelcomeTimestamp
    }

    /** After the wait: still needed (no newer welcome arrived meanwhile) and not re-posted here in the last 10 minutes. */
    fun mayRepostNow(joinTimestamp: Long, latestWelcomeTimestamp: Long?, lastOwnRepostAt: Long?, now: Long): Boolean {
        if (latestWelcomeTimestamp != null && latestWelcomeTimestamp >= joinTimestamp) return false
        return lastOwnRepostAt == null || now - lastOwnRepostAt >= MIN_INTERVAL_MS
    }

    fun randomDelayMs(random: Random = Random.Default): Long = random.nextLong(MIN_DELAY_MS, MAX_DELAY_MS + 1)

    /** The re-post content of the original welcome [original] (event [originalEventID]). */
    fun repost(original: PsstWelcomeMessage, originalEventID: String): PsstWelcomeMessage =
        PsstWelcomeMessage(body = original.body, repostOf = original.repostOf ?: originalEventID)
}

/** What the new member's app shows. */
object PsstWelcomeDisplay {
    /**
     * The newest welcome sent at or after the own join, unless the card of this room was closed.
     *
     * PSST (R-2701): only for new members — whoever was already a member when the welcome was set
     * ([welcomeSetTimestamp], `origin_server_ts` of the original welcome) gets no card, neither from the original nor
     * from the re-posts for later joins. This also keeps the card away from the admin who set it.
     */
    fun pick(
        received: List<PsstReceivedWelcome>,
        ownJoinTimestamp: Long?,
        dismissed: Boolean,
        welcomeSetTimestamp: Long? = null,
    ): PsstReceivedWelcome? {
        if (dismissed || ownJoinTimestamp == null) return null
        if (welcomeSetTimestamp != null && ownJoinTimestamp <= welcomeSetTimestamp) return null
        return received.filter { it.timestamp >= ownJoinTimestamp }.maxWithOrNull(compareBy({ it.timestamp }, { it.eventID }))
    }
}
