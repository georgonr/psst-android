/*
 * PSST (R-2612, L2-02)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstl2a.impl.rooms.PsstChannelCreationFlow
import io.element.android.features.psstl2a.impl.rooms.PsstChannelCreationResult
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.test.room.psst.l2a.FakePsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstChannelAccess
import io.element.android.libraries.psstl2a.PsstChannelCreationRequest
import io.element.android.libraries.psstl2a.PsstRoomCreationSpec
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PsstChannelCreationFlowTest {
    private val request =
        PsstChannelCreationRequest(name = " Novinky ", access = PsstChannelAccess.PUBLIC_LINK, aliasLocalPart = "novinky", creatorUserID = "@me:psst.pro")

    @Test
    fun `channel room, discussion room and both links`() = runTest {
        var n = 0
        val service = FakePsstL2aMatrixService(createRoomResult = { Result.success(RoomId(if (n++ == 0) "!chan:psst.pro" else "!disc:psst.pro")) })
        val result = PsstChannelCreationFlow.create(request, service, "Novinky – diskusia", "Komentáre k príspevkom kanála Novinky")
        assertThat(result).isEqualTo(PsstChannelCreationResult.Created(RoomId("!chan:psst.pro"), RoomId("!disc:psst.pro")))
        val (channel, discussion) = service.createdRooms
        assertThat(channel.isEncrypted).isTrue()
        assertThat(channel.name).isEqualTo("Novinky")
        assertThat(channel.joinRule).isEqualTo(PsstRoomCreationSpec.JoinRule.PublicJoin)
        assertThat(channel.aliasLocalPart).isEqualTo("novinky")
        assertThat(channel.historyVisibility).isEqualTo("shared")
        assertThat(channel.powerLevels.eventsDefault).isEqualTo(50)
        assertThat(channel.powerLevels.events["m.room.encrypted"]).isEqualTo(50)
        assertThat(channel.powerLevels.events["m.reaction"]).isEqualTo(50)
        assertThat(channel.powerLevels.invite).isEqualTo(0)
        assertThat(discussion.isEncrypted).isTrue()
        assertThat(discussion.name).isEqualTo("Novinky – diskusia")
        assertThat(discussion.joinRule).isEqualTo(PsstRoomCreationSpec.JoinRule.Restricted("!chan:psst.pro"))
        assertThat(discussion.powerLevels.eventsDefault).isEqualTo(0)
        assertThat(service.sentStates).containsExactly(
            Triple(RoomId("!chan:psst.pro"), PsstRoomsEventType.CHANNEL, """{"discussion_room":"!disc:psst.pro","version":1,"via":["psst.pro"]}"""),
            Triple(RoomId("!disc:psst.pro"), PsstRoomsEventType.CHANNEL_DISCUSSION, """{"channel_room":"!chan:psst.pro","version":1,"via":["psst.pro"]}"""),
        ).inOrder()
    }

    @Test
    fun `invalid input creates nothing`() = runTest {
        val service = FakePsstL2aMatrixService()
        val result = PsstChannelCreationFlow.create(request.copy(name = " ", aliasLocalPart = "Zlá adresa"), service, "", "")
        assertThat(result).isInstanceOf(PsstChannelCreationResult.Invalid::class.java)
        assertThat(service.createdRooms).isEmpty()
    }

    @Test
    fun `failures are reported per step`() = runTest {
        val failing = FakePsstL2aMatrixService(createRoomResult = { Result.failure(IllegalStateException()) })
        assertThat(PsstChannelCreationFlow.create(request, failing, "", "")).isEqualTo(PsstChannelCreationResult.ChannelRoomFailed)
        var n = 0
        val second = FakePsstL2aMatrixService(createRoomResult = {
            if (n++ ==
            0) {
                Result.success(RoomId("!c:psst.pro"))
            } else {
                Result.failure(IllegalStateException())
            }
        })
        assertThat(PsstChannelCreationFlow.create(request, second, "", "")).isEqualTo(PsstChannelCreationResult.DiscussionRoomFailed)
        val linking = FakePsstL2aMatrixService(sendResult = Result.failure(IllegalStateException()))
        assertThat(PsstChannelCreationFlow.create(request, linking, "", "")).isEqualTo(PsstChannelCreationResult.LinkingFailed)
    }
}
