/*
 * PSST (R-2612, L2-05): topics seen in a group, remembered on the device so that a topic stays a tab after its root
 * scrolled out of the loaded timeline (iOS PsstRoomsRegistry). Only room IDs, event IDs, titles and counters of rooms
 * this account is in — the same data the SDK store already holds.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.rooms

import android.content.Context
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstTopic
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put

interface PsstTopicsStore {
    fun topics(roomId: String): List<PsstTopic>
    fun store(roomId: String, topics: List<PsstTopic>)
}

class InMemoryPsstTopicsStore : PsstTopicsStore {
    private val map = mutableMapOf<String, List<PsstTopic>>()
    override fun topics(roomId: String) = map[roomId].orEmpty()
    override fun store(roomId: String, topics: List<PsstTopic>) {
        map[roomId] = topics
    }
}

@SingleIn(SessionScope::class)
@Inject
class PrefsPsstTopicsStore(
    matrixClient: MatrixClient,
    @ApplicationContext context: Context,
) : PsstTopicsStore {
    private val prefs = context.getSharedPreferences("psst_topics_${matrixClient.sessionId.value.hashCode()}", Context.MODE_PRIVATE)

    override fun topics(roomId: String): List<PsstTopic> {
        val raw = prefs.getString(roomId, null) ?: return emptyList()
        val array = runCatching { Json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            PsstTopic(
                rootEventID = PsstJson.str(o["root"]) ?: return@mapNotNull null,
                title = PsstJson.str(o["title"]) ?: return@mapNotNull null,
                closedByAuthor = PsstJson.bool(o["closed"]) ?: false,
                senderID = PsstJson.str(o["sender"]).orEmpty(),
                createdAt = PsstJson.long(o["created"]) ?: 0,
                replyCount = PsstJson.int(o["replies"]) ?: 0,
                lastActivity = PsstJson.long(o["activity"]) ?: 0,
            )
        }
    }

    override fun store(roomId: String, topics: List<PsstTopic>) {
        val array: JsonArray = buildJsonArray {
            for (topic in topics) {
                add(
                    buildJsonObject {
                        put("root", topic.rootEventID)
                        put("title", topic.title)
                        put("closed", topic.closedByAuthor)
                        put("sender", topic.senderID)
                        put("created", topic.createdAt)
                        put("replies", topic.replyCount)
                        put("activity", topic.lastActivity)
                    }
                )
            }
        }
        prefs.edit().putString(roomId, array.toString()).apply()
    }
}
