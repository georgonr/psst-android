/*
 * PSST (R-2701, A): community service against the spec JSON (with fakes of the Matrix layer).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstcommunity.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstl2a.api.PsstChannelCreator
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.room.psst.community.FakePsstCommunityMatrixService
import io.element.android.libraries.psstcommunity.PsstCommunityCreationRequest
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DefaultPsstCommunityServiceTest {
    private class InMemoryStore : PsstCommunityStore {
        val announcements = mutableMapOf<RoomId, String?>()
        val joined = mutableSetOf<RoomId>()
        override fun announcements(spaceId: RoomId) = announcements[spaceId]
        override fun setAnnouncements(spaceId: RoomId, roomId: String?) {
            announcements[spaceId] = roomId
        }
        override fun isAutoJoined(spaceId: RoomId) = spaceId in joined
        override fun setAutoJoined(spaceId: RoomId) {
            joined += spaceId
        }
    }

    private class RecordingChannelCreator : PsstChannelCreator {
        val calls = mutableListOf<Pair<String, RoomId?>>()
        override suspend fun createChannel(name: String, topic: String, isPublic: Boolean, aliasLocalPart: String, communitySpaceId: RoomId?): Result<RoomId> {
            calls += name to communitySpaceId
            return Result.success(ANNOUNCEMENTS)
        }
    }

    private val matrix = FakePsstCommunityMatrixService(ownUserId = "@me:psst.pro")
    private val creator = RecordingChannelCreator()
    private val store = InMemoryStore()
    private val client = FakeMatrixClient()
    private val service = DefaultPsstCommunityService(client, matrix, creator, store)

    @Test
    fun `create community sends the spec events in order`() = runTest {
        val spaceId = service.createCommunity(
            PsstCommunityCreationRequest(name = "Klub", creatorUserID = "@me:psst.pro"),
            announcementsName = "Oznámenia",
        ).getOrThrow()
        assertThat(spaceId).isEqualTo(SPACE)
        assertThat(matrix.createdRooms.single()).contains(""""creation_content":{"type":"m.space"}""")
        assertThat(creator.calls).containsExactly("Oznámenia" to SPACE)
        assertThat(matrix.sentStates).containsExactly(
            SPACE to Triple("m.space.child", ANNOUNCEMENTS.value, """{"order":"0","suggested":true,"via":["psst.pro"]}"""),
            ANNOUNCEMENTS to Triple("m.space.parent", SPACE.value, """{"canonical":true,"via":["psst.pro"]}"""),
            SPACE to Triple("eu.macet.psst.community", "", """{"announcements":"${ANNOUNCEMENTS.value}","version":1}"""),
        ).inOrder()
        assertThat(store.announcements[SPACE]).isEqualTo(ANNOUNCEMENTS.value)
        assertThat(store.isAutoJoined(SPACE)).isTrue()
    }

    @Test
    fun `create community needs a name`() = runTest {
        val result = service.createCommunity(PsstCommunityCreationRequest(name = " ", creatorUserID = "@me:psst.pro"), "A")
        assertThat(result.isFailure).isTrue()
        assertThat(matrix.createdRooms).isEmpty()
    }

    @Test
    fun `add child opens an invite-only room to the members, remove child empties the links`() = runTest {
        matrix.state[Triple(GROUP, "m.room.join_rules", "")] = """{"join_rule":"invite"}"""
        service.addChild(SPACE, GROUP, openToMembers = true).getOrThrow()
        assertThat(matrix.state[Triple(SPACE, "m.space.child", GROUP.value)]).isEqualTo("""{"via":["psst.pro"]}""")
        assertThat(matrix.state[Triple(GROUP, "m.space.parent", SPACE.value)]).isEqualTo("""{"canonical":true,"via":["psst.pro"]}""")
        assertThat(matrix.state[Triple(GROUP, "m.room.join_rules", "")])
            .isEqualTo("""{"allow":[{"room_id":"${SPACE.value}","type":"m.room_membership"}],"join_rule":"restricted"}""")

        service.removeChild(SPACE, GROUP).getOrThrow()
        assertThat(matrix.state[Triple(SPACE, "m.space.child", GROUP.value)]).isEqualTo("{}")
        assertThat(matrix.state[Triple(GROUP, "m.space.parent", SPACE.value)]).isEqualTo("{}")
    }

    @Test
    fun `add child without power in the child still lists it`() = runTest {
        matrix.failingRooms = setOf(GROUP)
        service.addChild(SPACE, GROUP, openToMembers = true).getOrThrow()
        assertThat(matrix.state[Triple(SPACE, "m.space.child", GROUP.value)]).isEqualTo("""{"via":["psst.pro"]}""")
    }

    @Test
    fun `set admin in the space and in the children, reporting rooms without permission`() = runTest {
        val levels = """{"users":{"@me:psst.pro":100},"users_default":0,"state_default":100,"kick":100}"""
        matrix.state[Triple(SPACE, "m.room.power_levels", "")] = levels
        matrix.state[Triple(SPACE, "m.space.child", GROUP.value)] = """{"via":["psst.pro"]}"""
        matrix.state[Triple(SPACE, "m.space.child", OTHER.value)] = """{"via":["psst.pro"]}"""
        matrix.state[Triple(SPACE, "m.space.child", "!removed:psst.pro")] = "{}"
        matrix.state[Triple(GROUP, "m.room.power_levels", "")] = levels
        matrix.state[Triple(OTHER, "m.room.power_levels", "")] = """{"users":{"@me:psst.pro":50},"state_default":100}"""

        val result = service.setAdmin(SPACE, "@bob:psst.pro", isAdmin = true).getOrThrow()
        assertThat(result.failedRooms).containsExactly(OTHER)
        assertThat(matrix.state[Triple(SPACE, "m.room.power_levels", "")]).contains(""""@bob:psst.pro":100""")
        assertThat(matrix.state[Triple(GROUP, "m.room.power_levels", "")]).contains(""""@bob:psst.pro":100""")
        assertThat(service.admins(SPACE).getOrThrow()).containsExactly("@bob:psst.pro", "@me:psst.pro").inOrder()
    }

    @Test
    fun `remove from community kicks from the children, then the space`() = runTest {
        val levels = """{"users":{"@me:psst.pro":100},"kick":50}"""
        matrix.state[Triple(SPACE, "m.room.power_levels", "")] = levels
        matrix.state[Triple(SPACE, "m.room.member", "@bob:psst.pro")] = """{"membership":"join"}"""
        matrix.state[Triple(SPACE, "m.space.child", GROUP.value)] = """{"via":["psst.pro"]}"""
        matrix.state[Triple(SPACE, "m.space.child", OTHER.value)] = """{"via":["psst.pro"]}"""
        matrix.state[Triple(GROUP, "m.room.power_levels", "")] = levels
        matrix.state[Triple(GROUP, "m.room.member", "@bob:psst.pro")] = """{"membership":"knock"}"""
        matrix.state[Triple(OTHER, "m.room.power_levels", "")] = """{"users":{"@bob:psst.pro":100}}"""
        matrix.state[Triple(OTHER, "m.room.member", "@bob:psst.pro")] = """{"membership":"join"}"""

        val result = service.removeFromCommunity(SPACE, "@bob:psst.pro", "Removed").getOrThrow()
        assertThat(matrix.kicks.map { it.first }).containsExactly(GROUP, SPACE).inOrder()
        assertThat(matrix.kicks.first().third).isEqualTo("Removed")
        assertThat(result.failedRooms).containsExactly(OTHER)
    }

    @Test
    fun `auto-join the announcements channel once`() = runTest {
        matrix.state[Triple(SPACE, "eu.macet.psst.community", "")] = """{"announcements":"${ANNOUNCEMENTS.value}","version":1}"""
        val joins = mutableListOf<String>()
        client.joinRoomByIdOrAliasLambda = { id, via ->
            joins += id.identifier + via
            Result.success(null)
        }
        service.autoJoinAnnouncements(SPACE)
        assertThat(joins).containsExactly(ANNOUNCEMENTS.value + listOf("psst.pro"))
        assertThat(store.isAutoJoined(SPACE)).isTrue()

        // Not a psst community: nothing to join
        service.autoJoinAnnouncements(OTHER)
        assertThat(joins).hasSize(1)
        assertThat(store.isAutoJoined(OTHER)).isTrue()
    }

    private companion object {
        val SPACE = RoomId("!space1:psst.pro")
        val ANNOUNCEMENTS = RoomId("!ann:psst.pro")
        val GROUP = RoomId("!group:psst.pro")
        val OTHER = RoomId("!other:psst.pro")
    }
}
