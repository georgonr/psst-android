/*
 * PSST (R-2701): community codecs against the exact JSON of the shared spec R-2701 (section A).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcommunity

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2a.PsstChannelAccess
import io.element.android.libraries.psstl2a.PsstChannelCreationRequest
import io.element.android.libraries.psstl2a.PsstChannelSpecs
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstRoomCreationSpec
import kotlinx.serialization.json.JsonObject
import org.junit.Test

class PsstCommunityTest {
    @Test
    fun `community state matches the spec`() {
        val state = PsstCommunityState(announcementsRoomID = "!a:psst.pro")
        assertThat(state.json).isEqualTo("""{"announcements":"!a:psst.pro","version":1}""")
        assertThat(PsstCommunityState.fromJson(state.json)).isEqualTo(state)
        assertThat(PsstCommunityState.fromJson("{}")).isNull()
        assertThat(PsstCommunityState.fromJson("junk")).isNull()
        assertThat(PsstCommunityState.fromJson("""{"version":2,"announcements":"#x:y","new":1}""")).isEqualTo(PsstCommunityState(null, 2))
    }

    @Test
    fun `space child and parent match the spec`() {
        assertThat(PsstSpaceChild(via = listOf("psst.pro")).json).isEqualTo("""{"via":["psst.pro"]}""")
        assertThat(PsstSpaceChild.announcements(listOf("psst.pro")).json).isEqualTo("""{"order":"0","suggested":true,"via":["psst.pro"]}""")
        assertThat(PsstSpaceParent(via = listOf("psst.pro")).json).isEqualTo("""{"canonical":true,"via":["psst.pro"]}""")
        assertThat(PsstSpaceChild.fromJson("""{"order":"0","suggested":true,"via":["psst.pro"]}""")).isEqualTo(PsstSpaceChild.announcements(listOf("psst.pro")))
        // Removed: {} (and a child without via)
        assertThat(PsstSpaceChild.fromJson(PsstSpaceLink.REMOVED_JSON)).isNull()
        assertThat(PsstSpaceChild.fromJson("""{"via":[]}""")).isNull()
        assertThat(PsstSpaceParent.fromJson("{}")).isNull()
        assertThat(PsstSpaceParent.fromJson("""{"via":["psst.pro"]}""")).isEqualTo(PsstSpaceParent(listOf("psst.pro"), canonical = false))
        assertThat(psstViaFor("@alice:psst.pro")).containsExactly("psst.pro")
        assertThat(psstViaFor("nonsense")).containsExactly("psst.pro")
    }

    @Test
    fun `join rules match the spec`() {
        assertThat(PsstJoinRule.restrictedTo("!s:psst.pro").json)
            .isEqualTo("""{"allow":[{"room_id":"!s:psst.pro","type":"m.room_membership"}],"join_rule":"restricted"}""")
        assertThat(PsstJoinRule.Knock.json).isEqualTo("""{"join_rule":"knock"}""")
        assertThat(PsstJoinRule.Public.json).isEqualTo("""{"join_rule":"public"}""")
        assertThat(PsstJoinRule.fromJson("""{"allow":[{"room_id":"!s","type":"m.room_membership"},{"type":"x"}],"join_rule":"restricted"}"""))
            .isEqualTo(PsstJoinRule.Restricted(listOf("!s")))
        assertThat(PsstJoinRule.fromJson("""{"join_rule":"knock"}""")!!.needsApproval).isTrue()
        assertThat(PsstJoinRule.fromJson("""{"join_rule":"private"}""")).isEqualTo(PsstJoinRule.Other("private"))
        assertThat(PsstJoinRule.fromJson("{}")).isNull()
    }

    @Test
    fun `space creation body - anyone with the link`() {
        val request = PsstCommunityCreationRequest(name = "  Klub ", description = " Náš klub ", creatorUserID = "@a:psst.pro")
        assertThat(PsstJson.string(PsstCommunitySpecs.createSpaceBody(request))).isEqualTo(
            """{"creation_content":{"type":"m.space"},"initial_state":[""" +
                """{"content":{"join_rule":"public"},"state_key":"","type":"m.room.join_rules"},""" +
                """{"content":{"history_visibility":"shared"},"state_key":"","type":"m.room.history_visibility"}],""" +
                """"name":"Klub","power_level_content_override":{"ban":100,"events_default":100,"invite":0,"kick":100,"redact":100,""" +
                """"state_default":100},"preset":"private_chat","topic":"Náš klub","visibility":"private"}"""
        )
    }

    @Test
    fun `space creation body - on approval with an icon and no description`() {
        val request = PsstCommunityCreationRequest(
            name = "Klub",
            access = PsstCommunityAccess.ON_APPROVAL,
            creatorUserID = "@a:psst.pro",
            avatarUrl = "mxc://psst.pro/icon",
        )
        assertThat(PsstJson.string(PsstCommunitySpecs.createSpaceBody(request))).isEqualTo(
            """{"creation_content":{"type":"m.space"},"initial_state":[""" +
                """{"content":{"join_rule":"knock"},"state_key":"","type":"m.room.join_rules"},""" +
                """{"content":{"history_visibility":"shared"},"state_key":"","type":"m.room.history_visibility"},""" +
                """{"content":{"url":"mxc://psst.pro/icon"},"state_key":"","type":"m.room.avatar"}],""" +
                """"name":"Klub","power_level_content_override":{"ban":100,"events_default":100,"invite":100,"kick":100,"redact":100,""" +
                """"state_default":100},"preset":"private_chat","visibility":"private"}"""
        )
        assertThat(PsstCommunitySpecs.isValid(request.copy(name = "  "))).isFalse()
    }

    // PSST (R-2701): live test on psst.pro (room version 12): createRoom failed with HTTP 400 "Creator user … must not
    // appear in content.users" and left a half-created space behind.
    @Test
    fun `space creation body never lists the creator in the power level users`() {
        for (access in PsstCommunityAccess.entries) {
            val body = PsstCommunitySpecs.createSpaceBody(PsstCommunityCreationRequest(name = "K", access = access, creatorUserID = "@a:psst.pro"))
            val levels = body["power_level_content_override"] as JsonObject
            assertThat(levels.containsKey("users")).isFalse()
            assertThat(PsstJson.string(body)).doesNotContain("@a:psst.pro")
        }
    }

    @Test
    fun `announcements and private community channels are restricted to the space`() {
        val announcements = PsstChannelCreationRequest(
            name = "Oznámenia",
            access = PsstChannelAccess.INVITE_ONLY,
            creatorUserID = "@a:psst.pro",
            communitySpaceID = "!s:psst.pro",
        )
        val spec = PsstChannelSpecs.channelRoom(announcements)
        assertThat(spec.joinRule).isEqualTo(PsstRoomCreationSpec.JoinRule.Restricted("!s:psst.pro"))
        assertThat(spec.isEncrypted).isTrue()
        assertThat(spec.powerLevels.levelToSend("m.room.encrypted")).isEqualTo(50)
        // The discussion room stays restricted to the channel
        assertThat(PsstChannelSpecs.discussionRoom(announcements, "!c:psst.pro", "d", "t").joinRule)
            .isEqualTo(PsstRoomCreationSpec.JoinRule.Restricted("!c:psst.pro"))
        // A public channel in a community stays public, a channel outside a community is unchanged
        assertThat(PsstChannelSpecs.channelRoom(announcements.copy(access = PsstChannelAccess.PUBLIC_LINK)).joinRule)
            .isEqualTo(PsstRoomCreationSpec.JoinRule.PublicJoin)
        assertThat(PsstChannelSpecs.channelRoom(announcements.copy(communitySpaceID = null)).joinRule)
            .isEqualTo(PsstRoomCreationSpec.JoinRule.Invite)
    }

    @Test
    fun `power levels for admins`() {
        val levels = PsstPowerLevels.fromJson(
            """{"users":{"@a:x":100,"@b:x":50},"users_default":0,"state_default":100,"kick":100,"events":{"m.room.power_levels":100}}"""
        )!!
        assertThat(levels.usersWithLevel(100)).containsExactly("@a:x")
        assertThat(levels.canSetLevel("@a:x", "@c:x", 100)).isTrue()
        assertThat(levels.canSetLevel("@b:x", "@c:x", 50)).isFalse()
        val promoted = levels.settingLevel("@c:x", 100)
        assertThat(promoted.userLevel("@c:x")).isEqualTo(100)
        // Admins cannot demote each other (equal level), but may demote themselves
        assertThat(promoted.canSetLevel("@a:x", "@c:x", 0)).isFalse()
        assertThat(promoted.canSetLevel("@c:x", "@c:x", 0)).isTrue()
        assertThat(promoted.settingLevel("@c:x", 0).json).contains(""""@c:x":0""")
        assertThat(levels.canKick("@a:x", "@b:x")).isTrue()
        assertThat(levels.canKick("@b:x", "@a:x")).isFalse()
        assertThat(levels.canKick("@a:x", "@a:x")).isFalse()
        // Room version 12: the creator outranks admins and is not in "users"
        val v12 = levels.copy(creators = setOf("@z:x"))
        assertThat(v12.canSetLevel("@z:x", "@a:x", 0)).isTrue()
        assertThat(v12.canSetLevel("@a:x", "@z:x", 0)).isFalse()
        assertThat(v12.canKick("@z:x", "@a:x")).isTrue()
    }

    @Test
    fun `community screen order and room membership`() {
        data class Child(val id: String, val joined: Boolean)
        val children = listOf(Child("!g1", false), Child("!g2", true), Child("!a", true), Child("!g3", false), Child("!g4", true))
        val ordered = PsstCommunityOrdering.order(children, "!a", { it.id }, { it.joined })
        assertThat(ordered.map { it.id }).containsExactly("!a", "!g2", "!g4", "!g1", "!g3").inOrder()
        assertThat(PsstCommunityOrdering.order(children, null, { it.id }, { it.joined }).first().id).isEqualTo("!g2")

        val spaces = mapOf("!s2" to setOf("!r1"), "!s1" to setOf("!r1", "!r2"))
        assertThat(PsstCommunityOrdering.communityOf("!r1", spaces, null)).isEqualTo("!s1")
        assertThat(PsstCommunityOrdering.communityOf("!r3", spaces, "!s2")).isEqualTo("!s2")
        assertThat(PsstCommunityOrdering.communityOf("!r3", spaces, "!unknown")).isNull()
    }

    @Test
    fun `remove from community kicks where possible, space last`() {
        val (kick, failed) = PsstCommunityRemoval.plan(
            children = listOf(
                PsstRemovalTarget("!a", "join", canKick = true),
                PsstRemovalTarget("!g", "knock", canKick = false),
                PsstRemovalTarget("!h", "leave", canKick = true),
                PsstRemovalTarget("!i", null, canKick = true),
                PsstRemovalTarget("!j", "invite", canKick = true),
            ),
            space = PsstRemovalTarget("!s", "join", canKick = true),
        )
        assertThat(kick).containsExactly("!a", "!j", "!s").inOrder()
        assertThat(failed).containsExactly("!g")
    }
}
