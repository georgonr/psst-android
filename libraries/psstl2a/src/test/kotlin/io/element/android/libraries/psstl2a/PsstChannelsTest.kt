/*
 * PSST (R-2612, L2-02, L2-03): channel codecs, power levels, anchors and comments — same cases and JSON as
 * psst-ios PsstRooms Tests/ChannelTests.swift.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

class PsstChannelsTest {
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.content
    private fun JsonObject.obj(key: String) = this[key] as JsonObject

    @Test
    fun `channel state round trip`() {
        val state = PsstChannelState(discussionRoomID = "!d:psst.pro", via = listOf("psst.pro"))
        assertThat(state.json).isEqualTo("""{"discussion_room":"!d:psst.pro","version":1,"via":["psst.pro"]}""")
        assertThat(PsstChannelState.fromJson(state.json)).isEqualTo(state)
        // Removed state ({}), foreign junk and a bad room ID
        assertThat(PsstChannelState.fromJson("{}")).isNull()
        assertThat(PsstChannelState.fromJson("not json")).isNull()
        assertThat(PsstChannelState.fromJson(null)).isNull()
        assertThat(PsstChannelState.fromJson("""{"version":1,"discussion_room":"#alias:x"}""")!!.discussionRoomID).isNull()
        // Newer versions stay readable
        assertThat(PsstChannelState.fromJson("""{"version":2,"discussion_room":"!d","extra":true}""")!!.discussionRoomID).isEqualTo("!d")
        assertThat(PsstChannelState.fromJson("""{"version":"1"}""")).isNull()
        assertThat(PsstChannelState.fromJson("""{"version":1,"via":["a",3]}""")!!.via).isEmpty()
    }

    @Test
    fun `discussion state round trip`() {
        val state = PsstChannelDiscussionState(channelRoomID = "!c:psst.pro", via = listOf("psst.pro"))
        assertThat(state.json).isEqualTo("""{"channel_room":"!c:psst.pro","version":1,"via":["psst.pro"]}""")
        assertThat(PsstChannelDiscussionState.fromJson(state.json)).isEqualTo(state)
        assertThat(PsstChannelDiscussionState.fromJson("""{"version":1}""")).isNull()
        assertThat(PsstChannelDiscussionState.fromJson("""[1]""")).isNull()
    }

    @Test
    fun `channel room only lets admins post`() {
        val request =
            PsstChannelCreationRequest(name = "  Novinky ", access = PsstChannelAccess.PUBLIC_LINK, aliasLocalPart = "Novinky", creatorUserID = "@a:psst.pro")
        val spec = PsstChannelSpecs.channelRoom(request)
        assertThat(spec.isEncrypted).isTrue()
        assertThat(spec.name).isEqualTo("Novinky")
        assertThat(spec.aliasLocalPart).isEqualTo("novinky")
        assertThat(spec.joinRule).isEqualTo(PsstRoomCreationSpec.JoinRule.PublicJoin)
        assertThat(spec.historyVisibility).isEqualTo("shared")
        val members = spec.powerLevels.usersDefault ?: 0
        for (type in listOf("m.room.encrypted", "m.room.message", "m.reaction", "anything.else")) {
            assertThat(spec.powerLevels.levelToSend(type)).isGreaterThan(members)
            assertThat(spec.powerLevels.levelToSend(type)).isAtMost(50)
        }
        assertThat(spec.powerLevels).isEqualTo(
            PsstPowerLevelsSpec(
                usersDefault = 0,
                eventsDefault = 50,
                stateDefault = 50,
                ban = 50,
                kick = 50,
                redact = 50,
                invite = 0,
                events = mapOf(
                    "m.room.encrypted" to 50,
                    "m.room.message" to 50,
                    "m.reaction" to 50,
                    "m.call.member" to 100,
                    "org.matrix.msc3401.call.member" to 100,
                ),
            )
        )
        val invite = PsstChannelSpecs.channelRoom(
            PsstChannelCreationRequest(name = "X", access = PsstChannelAccess.INVITE_ONLY, aliasLocalPart = "x", creatorUserID = "@a:psst.pro")
        )
        assertThat(invite.joinRule).isEqualTo(PsstRoomCreationSpec.JoinRule.Invite)
        assertThat(invite.preset).isEqualTo(PsstRoomCreationSpec.Preset.PRIVATE_CHAT)
        assertThat(invite.powerLevels.invite).isEqualTo(50)
        assertThat(spec.preset).isEqualTo(PsstRoomCreationSpec.Preset.PUBLIC_CHAT)
        assertThat(PsstChannelSpecs.channelRoom(request.copy(topic = "  ")).topic).isNull()
    }

    @Test
    fun `discussion room lets members comment and is restricted to the channel`() {
        val request = PsstChannelCreationRequest(name = "Novinky", creatorUserID = "@a:psst.pro")
        val spec = PsstChannelSpecs.discussionRoom(request, "!c:psst.pro", name = "Novinky – diskusia", topic = "Komentáre")
        assertThat(spec.isEncrypted).isTrue()
        assertThat(spec.joinRule).isEqualTo(PsstRoomCreationSpec.JoinRule.Restricted("!c:psst.pro"))
        assertThat(spec.powerLevels.levelToSend("m.room.encrypted")).isEqualTo(0)
        assertThat(spec.powerLevels.stateDefault).isEqualTo(50)
        assertThat(spec.powerLevels.invite).isEqualTo(50)
        assertThat(spec.aliasLocalPart).isNull()
        assertThat(spec.name).contains("Novinky")
        assertThat(spec.historyVisibility).isEqualTo("shared")
    }

    @Test
    fun `alias rules`() {
        assertThat(PsstChannelSpecs.isValidAliasLocalPart("novinky-ilava_2")).isTrue()
        assertThat(PsstChannelSpecs.isValidAliasLocalPart("")).isFalse()
        assertThat(PsstChannelSpecs.isValidAliasLocalPart("Novinky")).isFalse()
        assertThat(PsstChannelSpecs.isValidAliasLocalPart("noviny:x")).isFalse()
        assertThat(PsstChannelSpecs.isValidAliasLocalPart("čaj")).isFalse()
        assertThat(PsstChannelSpecs.isValidAliasLocalPart("a".repeat(65))).isFalse()
        assertThat(PsstChannelSpecs.suggestedAlias("Novinky z Ilavy!")).isEqualTo("novinky-z-ilavy")
        assertThat(PsstChannelSpecs.suggestedAlias("Ďaleké Šťastie")).isEqualTo("daleke-stastie")
        assertThat(PsstChannelSpecs.suggestedAlias("  Mesto Ilava  ")).isEqualTo("mesto-ilava")
        assertThat(PsstChannelSpecs.validate(PsstChannelCreationRequest(name = " ", aliasLocalPart = "Bad Alias", creatorUserID = "@a:x")))
            .containsExactly(PsstChannelValidationError.MISSING_NAME, PsstChannelValidationError.INVALID_ALIAS)
            .inOrder()
        assertThat(PsstChannelSpecs.validate(PsstChannelCreationRequest(name = "Ok", creatorUserID = "@a:x"))).isEmpty()
        assertThat(PsstChannelCreationRequest(name = "x", creatorUserID = "@a:x").serverName).isEqualTo("x")
        assertThat(PsstChannelCreationRequest(name = "x", creatorUserID = "@a").serverName).isEqualTo("psst.pro")
    }

    @Test
    fun `anchor has a readable body and the reference`() {
        val body = "💬 Komentáre k príspevku v kanáli Ilava: „" + PsstRoomsText.excerpt("Zajtra nepôjde voda\nna Hlavnej ulici.") +
            "“\nhttps://psst.pro/r/!c:psst.pro/\$p1?via=psst.pro"
        val content = PsstChannelEvents.anchorContent(postEventID = "\$p1", channelRoomID = "!c:psst.pro", body = body)
        assertThat(content.str("msgtype")).isEqualTo("m.text")
        assertThat(content.str("body")).contains("Zajtra nepôjde voda na Hlavnej ulici.")
        assertThat(PsstJson.string(content.obj("eu.macet.psst.channel_post"))).isEqualTo("""{"event_id":"${'$'}p1","room_id":"!c:psst.pro"}""")
        // Round trip through JSON, as the discussion timeline delivers it
        val eventJson = PsstJson.string(
            buildJsonObject {
                put("type", "m.room.message")
                put("event_id", "\$a")
                put("content", content)
            }
        )
        val anchor = PsstChannelAnchor.parse(eventID = "\$a", eventJSON = eventJson, timestamp = 0, replyCount = 2)!!
        assertThat(anchor.post).isEqualTo(PsstChannelPostRef("!c:psst.pro", "\$p1"))
        assertThat(anchor.replyCount).isEqualTo(2)
        // A normal message is no anchor; neither is a broken reference
        assertThat(PsstChannelAnchor.parse("\$x", """{"content":{"msgtype":"m.text","body":"hi"}}""", 0)).isNull()
        assertThat(PsstChannelAnchor.parse("\$x", """{"content":{"eu.macet.psst.channel_post":{"room_id":"!c","event_id":"p"}}}""", 0)).isNull()
        assertThat(PsstChannelAnchor.parse("\$x", "garbage", 0)).isNull()
    }

    @Test
    fun `comment is a standard thread reply`() {
        val content = PsstChannelEvents.commentContent(body = "Super", anchorEventID = "\$a", latestThreadEventID = "\$c1")
        assertThat(PsstJson.string(content)).isEqualTo(
            """{"body":"Super","m.relates_to":{"event_id":"${'$'}a","is_falling_back":true,""" +
                """"m.in_reply_to":{"event_id":"${'$'}c1"},"rel_type":"m.thread"},"msgtype":"m.text"}"""
        )
        val first = PsstChannelEvents.commentContent(body = "1st", anchorEventID = "\$a", latestThreadEventID = null)
        assertThat(first.obj("m.relates_to").obj("m.in_reply_to").str("event_id")).isEqualTo("\$a")
        val reaction = PsstChannelEvents.reactionContent(key = "👍", anchorEventID = "\$a")
        assertThat(PsstJson.string(reaction)).isEqualTo("""{"m.relates_to":{"event_id":"${'$'}a","key":"👍","rel_type":"m.annotation"}}""")
    }

    @Test
    fun excerpt() {
        assertThat(PsstRoomsText.excerpt("a\nb")).isEqualTo("a b")
        assertThat(PsstRoomsText.excerpt("x".repeat(200), limit = 10)).isEqualTo("xxxxxxxxxx…")
        assertThat(PsstRoomsText.excerpt("😀".repeat(5), limit = 3)).isEqualTo("😀😀😀…")
        assertThat(PsstRoomsText.serverName("@a:psst.pro")).isEqualTo("psst.pro")
        assertThat(PsstRoomsText.serverName("@a")).isNull()
    }

    @Test
    fun `earliest anchor wins`() {
        val ref = PsstChannelPostRef("!c", "\$p")
        val t = 1_000_000L
        val late = PsstChannelAnchor("\$late", ref, t + 5000, replyCount = 1)
        val early = PsstChannelAnchor(
            "\$early",
            ref,
            t,
            replyCount = 4,
            reactions = listOf(PsstReactionCount("👍", 1, false), PsstReactionCount("❤️", 3, true), PsstReactionCount("x", 0, false)),
        )
        val foreign = PsstChannelAnchor("\$f", PsstChannelPostRef("!other", "\$p2"), t)
        val summaries = PsstChannelMerge.summaries(listOf(late, early, foreign), "!c")
        assertThat(summaries).hasSize(1)
        assertThat(summaries["\$p"]!!.anchorEventID).isEqualTo("\$early")
        assertThat(summaries["\$p"]!!.commentCount).isEqualTo(4)
        assertThat(summaries["\$p"]!!.reactions.map { it.key }).containsExactly("❤️", "👍").inOrder()
        // same time: smaller event ID
        val tie = PsstChannelMerge.summaries(listOf(PsstChannelAnchor("\$b", ref, t), PsstChannelAnchor("\$a", ref, t)), "!c")
        assertThat(tie["\$p"]!!.anchorEventID).isEqualTo("\$a")
        assertThat(PsstChannelPostSummary.empty.anchorEventID).isNull()
    }

    @Test
    fun `reaction toggles are optimistic`() {
        val start = listOf(PsstReactionCount("👍", 2, false))
        val added = PsstChannelMerge.toggled(start, "👍")
        assertThat(added).containsExactly(PsstReactionCount("👍", 3, true))
        assertThat(PsstChannelMerge.toggled(added, "👍")).containsExactly(PsstReactionCount("👍", 2, false))
        assertThat(PsstChannelMerge.toggled(start, "🙏")).containsExactly(PsstReactionCount("👍", 2, false), PsstReactionCount("🙏", 1, true)).inOrder()
        assertThat(PsstChannelMerge.toggled(listOf(PsstReactionCount("🙏", 1, true)), "🙏")).isEmpty()
    }
}
