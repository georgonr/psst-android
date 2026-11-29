/*
 * PSST (R-2612, L2-10)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstl2a.api.PsstSaveRequest
import io.element.android.features.psstl2a.impl.organize.PsstSavedBackend
import io.element.android.features.psstl2a.impl.organize.PsstSavedMessagesLogic
import io.element.android.features.psstl2a.test.FakePsstNoForwardService
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstl2a.PsstJson
import kotlinx.coroutines.test.runTest
import org.junit.Test

private class FakeSavedBackend(
    var local: String? = null,
    var server: String? = local,
    val joined: MutableSet<String> = mutableSetOf(),
    var createResult: Result<RoomId> = Result.success(RoomId("!new:psst.pro")),
) : PsstSavedBackend {
    val written = mutableListOf<String>()
    val sent = mutableListOf<Pair<RoomId, String>>()
    var created = 0
    var serverAfterCreate: String? = null
    override var createdHereJson: String? = null

    override suspend fun localRecordJson() = local
    override suspend fun fetchRecordJson(): Result<String?> = Result.success(if (created > 0 && serverAfterCreate != null) serverAfterCreate else server)
    override suspend fun writeRecordJson(json: String): Result<Unit> {
        written += json
        server = json
        local = json
        return Result.success(Unit)
    }

    override suspend fun isJoined(roomId: RoomId) = roomId.value in joined
    override suspend fun createRoom(): Result<RoomId> {
        created++
        return createResult.onSuccess { joined += it.value }
    }

    override suspend fun sendMessage(roomId: RoomId, contentJson: String): Result<Unit> {
        sent += roomId to contentJson
        return Result.success(Unit)
    }

    override fun now(): Long = 2_000
}

class PsstSavedMessagesLogicTest {
    private val noForward = FakePsstNoForwardService()

    private fun logic(backend: FakeSavedBackend) = PsstSavedMessagesLogic(backend, noForward) { "Alice · Room · 28. 11. 2026 15:47" }

    @Test
    fun `existing record on the server is used without creating a room`() = runTest {
        val backend = FakeSavedBackend(local = """{"created_ts":1000,"room_id":"!saved:psst.pro","version":1}""", joined = mutableSetOf("!saved:psst.pro"))
        val logic = logic(backend)
        assertThat(logic.resolveRoom(create = true)).isEqualTo(RoomId("!saved:psst.pro"))
        assertThat(backend.created).isEqualTo(0)
        assertThat(backend.written).isEmpty()
    }

    @Test
    fun `nothing known - created only on request, then written to the account data`() = runTest {
        val backend = FakeSavedBackend()
        val logic = logic(backend)
        assertThat(logic.resolveRoom(create = false)).isNull()
        assertThat(backend.created).isEqualTo(0)
        assertThat(logic.resolveRoom(create = true)).isEqualTo(RoomId("!new:psst.pro"))
        assertThat(backend.created).isEqualTo(1)
        assertThat(backend.written.single()).isEqualTo("""{"created_ts":2000,"room_id":"!new:psst.pro","version":1}""")
        assertThat(logic.savedRoomId.value).isEqualTo(RoomId("!new:psst.pro"))
    }

    @Test
    fun `race - an older room written by another device meanwhile wins`() = runTest {
        val backend = FakeSavedBackend(joined = mutableSetOf("!other:psst.pro"))
        backend.serverAfterCreate = """{"created_ts":1500,"room_id":"!other:psst.pro","version":1}"""
        val logic = logic(backend)
        assertThat(logic.resolveRoom(create = true)).isEqualTo(RoomId("!other:psst.pro"))
        assertThat(backend.written).isEmpty()
    }

    @Test
    fun `a recorded room the user left is not used`() = runTest {
        val backend = FakeSavedBackend(local = """{"created_ts":1000,"room_id":"!left:psst.pro","version":1}""")
        val logic = logic(backend)
        assertThat(logic.resolveRoom(create = true)).isEqualTo(RoomId("!new:psst.pro"))
    }

    @Test
    fun `refresh rewrites the account data when the room created here is older`() = runTest {
        val backend = FakeSavedBackend(local = """{"created_ts":5000,"room_id":"!b:psst.pro","version":1}""", joined = mutableSetOf("!a:psst.pro"))
        backend.createdHereJson = """{"created_ts":1000,"room_id":"!a:psst.pro","version":1}"""
        val logic = logic(backend)
        logic.refresh()
        assertThat(logic.savedRoomId.value).isEqualTo(RoomId("!a:psst.pro"))
        assertThat(backend.written.single()).contains("!a:psst.pro")
    }

    @Test
    fun `text is saved as a quote with its origin`() = runTest {
        val backend = FakeSavedBackend(local = """{"created_ts":1,"room_id":"!saved:psst.pro","version":1}""", joined = mutableSetOf("!saved:psst.pro"))
        val logic = logic(backend)
        val result = logic.save(request(text = "Ahoj\nsvet"))
        assertThat(result.isSuccess).isTrue()
        val (room, json) = backend.sent.single()
        assertThat(room).isEqualTo(RoomId("!saved:psst.pro"))
        val content = PsstJson.obj(json)!!
        assertThat(PsstJson.str(content["msgtype"])).isEqualTo("m.text")
        assertThat(PsstJson.str(content["body"])).isEqualTo("> Ahoj\n> svet\n\n— Alice · Room · 28. 11. 2026 15:47")
        assertThat(content["eu.macet.psst.saved_from"].toString()).contains("\$event")
    }

    @Test
    fun `media is forwarded, then the origin notice follows`() = runTest {
        val backend = FakeSavedBackend(local = """{"created_ts":1,"room_id":"!saved:psst.pro","version":1}""", joined = mutableSetOf("!saved:psst.pro"))
        val logic = logic(backend)
        val forwarded = mutableListOf<RoomId>()
        val result = logic.save(request(text = null) {
            forwarded += it
            Result.success(Unit)
        })
        assertThat(result.isSuccess).isTrue()
        assertThat(forwarded).containsExactly(RoomId("!saved:psst.pro"))
        val content = PsstJson.obj(backend.sent.single().second)!!
        assertThat(PsstJson.str(content["msgtype"])).isEqualTo("m.notice")
        assertThat(PsstJson.str(content["body"])).isEqualTo("↑ Alice · Room · 28. 11. 2026 15:47")
    }

    @Test
    fun `nothing is saved from a room with no forwarding`() = runTest {
        val backend = FakeSavedBackend(local = """{"created_ts":1,"room_id":"!saved:psst.pro","version":1}""", joined = mutableSetOf("!saved:psst.pro"))
        noForward.setEnabled(RoomId("!room:psst.pro"), true)
        val result = logic(backend).save(request(text = "x"))
        assertThat(result.isFailure).isTrue()
        assertThat(backend.sent).isEmpty()
    }

    private fun request(text: String?, forward: suspend (RoomId) -> Result<Unit> = { Result.success(Unit) }) = PsstSaveRequest(
        roomId = RoomId("!room:psst.pro"),
        roomName = "Room",
        eventId = EventId("\$event"),
        senderId = "@alice:psst.pro",
        senderName = "Alice",
        timestampMs = 1_764_341_220_000,
        text = text,
        forwardToRoom = forward,
    )
}
