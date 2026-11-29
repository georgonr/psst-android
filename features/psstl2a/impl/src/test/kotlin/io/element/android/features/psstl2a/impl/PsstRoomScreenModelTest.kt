/*
 * PSST (R-2612, L2-02 … L2-04)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstl2a.impl.rooms.InMemoryPsstTopicsStore
import io.element.android.features.psstl2a.impl.rooms.PsstRoomBackend
import io.element.android.features.psstl2a.impl.rooms.PsstRoomKind
import io.element.android.features.psstl2a.impl.rooms.PsstRoomScreenModel
import io.element.android.features.psstl2a.impl.rooms.PsstTimelineMessage
import io.element.android.features.psstl2a.impl.rooms.inThread
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstReactionCount
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import io.element.android.libraries.psstl2a.PsstTopic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

private val ROOM = RoomId("!room:psst.pro")
private val DISCUSSION = RoomId("!disc:psst.pro")

private class FakeRoomBackend : PsstRoomBackend {
    override val roomId = ROOM
    override val ownUserId = "@me:psst.pro"
    val states = MutableStateFlow<Map<Pair<RoomId, String>, String?>>(emptyMap())
    val timelines = MutableStateFlow<Map<RoomId, List<PsstTimelineMessage>>>(emptyMap())
    val sentMessages = mutableListOf<Pair<RoomId, String>>()
    val sentStates = mutableListOf<Triple<RoomId, String, String>>()
    val joined = mutableListOf<RoomId>()
    private var counter = 0

    override fun stateFlow(roomId: RoomId, eventType: String): Flow<String?> = states.map { it[roomId to eventType] }
    override suspend fun sendMessage(roomId: RoomId, contentJson: String): Result<EventId> {
        sentMessages += roomId to contentJson
        return Result.success(EventId("\$sent${++counter}"))
    }

    override suspend fun sendState(roomId: RoomId, eventType: String, contentJson: String): Result<Unit> {
        sentStates += Triple(roomId, eventType, contentJson)
        states.value += (roomId to eventType) to contentJson
        return Result.success(Unit)
    }

    override suspend fun ensureJoined(roomId: RoomId, via: List<String>): Boolean {
        joined += roomId
        return true
    }

    override fun messages(roomId: RoomId): Flow<List<PsstTimelineMessage>> = timelines.map { it[roomId].orEmpty() }
}

private fun message(
    id: String,
    body: String,
    json: String?,
    sender: String = "@bob:psst.pro",
    ts: Long = 1000,
    replies: Int = 0,
    edit: String? = null,
    reactions: List<PsstReactionCount> = emptyList(),
) = PsstTimelineMessage(id, sender, ts, body, { json }, { edit }, replies, null, reactions)

class PsstRoomScreenModelTest {
    private val backend = FakeRoomBackend()
    private val store = InMemoryPsstTopicsStore()

    private fun TestScope.model() = PsstRoomScreenModel(
        scope = backgroundScope,
        backend = backend,
        topicsStore = store,
        anchorBody = { name, excerpt, link -> "💬 Comments on a post in $name: “$excerpt”\n$link" },
        debounceMs = 0,
    ).also { it.start() }

    @Test
    fun `topic roots from iOS become tabs, closed ones last, admin-closed from the state`() = runTest {
        backend.states.value = mapOf((ROOM to PsstRoomsEventType.TOPICS) to """{"closed":["${'$'}t2"],"enabled":true}""")
        backend.timelines.value = mapOf(
            ROOM to listOf(
                message(
                    "\$t1",
                    "📌 Výlet",
                    """{"content":{"body":"📌 Výlet","eu.macet.psst.topic":{"closed":false,"title":"Výlet"},"msgtype":"m.text"}}""",
                    replies = 3
                ),
                message(
                    "\$t2",
                    "📌 Staré",
                    """{"content":{"body":"📌 Staré","eu.macet.psst.topic":{"closed":false,"title":"Staré"},"msgtype":"m.text"}}""",
                    ts = 2000
                ),
                message("\$x", "📌 not a topic", """{"content":{"body":"📌 not a topic","msgtype":"m.text"}}"""),
                message(
                    "\$t3",
                    "📌 Pôvodné",
                    """{"content":{"body":"📌 Pôvodné","eu.macet.psst.topic":{"closed":false,"title":"Pôvodné"},"msgtype":"m.text"}}""",
                    edit = """{"content":{"m.new_content":{"body":"🔒 Nové","eu.macet.psst.topic":{"closed":true,"title":"Nové"},"msgtype":"m.text"}}}"""
                ),
            )
        )
        val model = model()
        runCurrent()
        assertThat(model.kind.value).isInstanceOf(PsstRoomKind.Group::class.java)
        val topics = model.topics.value
        assertThat(topics.map { it.title }).containsExactly("Výlet", "Staré", "Nové").inOrder()
        assertThat(topics[0].replyCount).isEqualTo(3)
        assertThat(topics[1].closedByAdmin).isTrue()
        assertThat(topics[2].closedByAuthor).isTrue()
        // kept on the device
        assertThat(store.topics(ROOM.value)).hasSize(3)
    }

    @Test
    fun `creating, renaming and closing topics use the iOS wire format`() = runTest {
        backend.states.value = mapOf((ROOM to PsstRoomsEventType.TOPICS) to """{"enabled":true}""")
        val model = model()
        runCurrent()
        val created = model.createTopic("  Nákup\nna víkend ").getOrThrow()
        assertThat(backend.sentMessages.last().second)
            .isEqualTo("""{"body":"📌 Nákup na víkend","eu.macet.psst.topic":{"closed":false,"title":"Nákup na víkend"},"msgtype":"m.text"}""")
        val mine = model.topics.value.single { it.rootEventID == created.value }
        model.setClosed(mine, closed = true, canManage = false)
        assertThat(PsstJson.obj(backend.sentMessages.last().second)!!["m.relates_to"].toString()).contains("m.replace")
        assertThat(backend.sentMessages.last().second).contains("🔒 Nákup na víkend")
        val others = PsstTopic(rootEventID = "\$o", title = "Iné", senderID = "@bob:psst.pro", createdAt = 1)
        assertThat(model.canToggleClosed(others, canManage = false)).isFalse()
        assertThat(model.setClosed(others, closed = true, canManage = false).isFailure).isTrue()
        model.setClosed(others, closed = true, canManage = true)
        assertThat(backend.sentStates.last().third).isEqualTo("""{"closed":["${'$'}o"],"enabled":true}""")
        runCurrent()
        model.setTopicsEnabled(false)
        assertThat(backend.sentStates.last().third).isEqualTo("""{"closed":["${'$'}o"],"enabled":false}""")
        runCurrent()
        assertThat((model.kind.value as PsstRoomKind.Group).topics.enabled).isFalse()
    }

    @Test
    fun `channel - joins the discussion, reads anchors, creates one for the first comment`() = runTest {
        backend.states.value = mapOf(
            (ROOM to PsstRoomsEventType.CHANNEL) to """{"discussion_room":"!disc:psst.pro","version":1,"via":["psst.pro"]}"""
        )
        backend.timelines.value = mapOf(
            DISCUSSION to listOf(
                message(
                    "\$anchor1",
                    "💬 Comments on a post",
                    """{"content":{"body":"💬 …","eu.macet.psst.channel_post":{"event_id":"${'$'}post1","room_id":"!room:psst.pro"},"msgtype":"m.text"}}""",
                    replies = 2,
                    reactions = listOf(PsstReactionCount("👍", 3, includesMe = true)),
                ),
                // an anchor of another channel is ignored
                message("\$anchor9", "💬 x", """{"content":{"eu.macet.psst.channel_post":{"event_id":"${'$'}p","room_id":"!other:psst.pro"}}}"""),
            )
        )
        val model = model()
        runCurrent()
        assertThat(model.kind.value).isInstanceOf(PsstRoomKind.Channel::class.java)
        assertThat(backend.joined).contains(DISCUSSION)
        assertThat(model.summary("\$post1").commentCount).isEqualTo(2)
        assertThat(model.summary("\$post1").reactions.single().key).isEqualTo("👍")
        // existing anchor: no new message
        assertThat(model.anchorFor("\$post1", "Hello", "News")).isEqualTo(DISCUSSION to EventId("\$anchor1"))
        assertThat(backend.sentMessages).isEmpty()
        // first comment on another post: the anchor is sent to the discussion room
        val target = model.anchorFor("\$post2", "Druhý príspevok", "News")!!
        assertThat(target.first).isEqualTo(DISCUSSION)
        val (room, json) = backend.sentMessages.single()
        assertThat(room).isEqualTo(DISCUSSION)
        val content = PsstJson.obj(json)!!
        assertThat(content["eu.macet.psst.channel_post"].toString()).isEqualTo("""{"event_id":"${'$'}post2","room_id":"!room:psst.pro"}""")
        assertThat(PsstJson.str(content["msgtype"])).isEqualTo("m.text")
        assertThat(PsstJson.str(content["body"])).startsWith("💬 Comments on a post in News: “Druhý príspevok”\nhttps://psst.pro/r/")
        // second tap reuses it
        assertThat(model.anchorFor("\$post2", "Druhý príspevok", "News")).isEqualTo(target)
        assertThat(backend.sentMessages).hasSize(1)
    }

    @Test
    fun `discussion room is recognised`() = runTest {
        backend.states.value = mapOf(
            (ROOM to PsstRoomsEventType.CHANNEL_DISCUSSION) to """{"channel_room":"!chan:psst.pro","version":1,"via":["psst.pro"]}"""
        )
        val model = model()
        runCurrent()
        assertThat((model.kind.value as PsstRoomKind.Discussion).state.channelRoomID).isEqualTo("!chan:psst.pro")
    }

    @Test
    fun `malformed psst state falls back to a plain group`() = runTest {
        backend.states.value = mapOf(
            (ROOM to PsstRoomsEventType.CHANNEL) to "not json",
            (ROOM to PsstRoomsEventType.TOPICS) to """{"enabled":"yes"}""",
        )
        val model = model()
        runCurrent()
        assertThat((model.kind.value as PsstRoomKind.Group).topics.enabled).isFalse()
        assertThat(model.anchorFor("\$p", "x", "y")).isNull()
    }

    @Test
    fun `thread relation added to contents sent in a thread`() {
        val content = buildJsonObject { put("msgtype", "m.text") }
        assertThat(content.inThread(null)).isEqualTo(content)
        assertThat(PsstJson.string(content.inThread("\$root")))
            .isEqualTo(
                """{"m.relates_to":{"event_id":"${'$'}root","is_falling_back":true,"m.in_reply_to":{"event_id":"${'$'}root"},"rel_type":"m.thread"},"msgtype":"m.text"}"""
            )
    }
}
