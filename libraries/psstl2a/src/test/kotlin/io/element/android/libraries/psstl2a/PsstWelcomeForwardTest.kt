/*
 * PSST (R-2701, B1, B3): welcome message and forwarding with the source — the exact JSON of the shared spec R-2701.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import kotlin.random.Random

class PsstWelcomeForwardTest {
    @Test
    fun `welcome event and state match the spec`() {
        assertThat(PsstWelcomeMessage("Ahoj!").json).isEqualTo("""{"body":"Ahoj!","version":1}""")
        assertThat(PsstWelcomeMessage("Ahoj!", repostOf = "\$orig").json).isEqualTo("""{"body":"Ahoj!","repost_of":"${'$'}orig","version":1}""")
        assertThat(PsstWelcomeState(enabled = true, eventID = "\$orig").json).isEqualTo("""{"enabled":true,"event_id":"${'$'}orig","version":1}""")
        assertThat(PsstWelcomeState.OFF.json).isEqualTo("""{"enabled":false,"version":1}""")
        assertThat(PsstWelcomeState(enabled = false, eventID = "\$orig").json).isEqualTo("""{"enabled":false,"version":1}""")

        assertThat(PsstWelcomeMessage.fromJson("""{"body":"Ahoj!","repost_of":"${'$'}orig","version":1}"""))
            .isEqualTo(PsstWelcomeMessage("Ahoj!", "\$orig"))
        assertThat(PsstWelcomeMessage.fromJson("""{"body":" ","version":1}""")).isNull()
        assertThat(PsstWelcomeMessage.fromJson("""{"body":"x"}""")).isNull()
        assertThat(PsstWelcomeState.fromJson("""{"enabled":true,"event_id":"${'$'}e","version":1}""")).isEqualTo(PsstWelcomeState(true, "\$e"))
        assertThat(PsstWelcomeState.fromJson("{}")).isNull()
    }

    @Test
    fun `welcome text is trimmed and limited to 1000 characters`() {
        assertThat(PsstWelcomeMessage.normalizedBody("  ")).isNull()
        assertThat(PsstWelcomeMessage.normalizedBody(" Ahoj \n")).isEqualTo("Ahoj")
        val limited = PsstWelcomeMessage.normalizedBody("😀".repeat(1200))!!
        assertThat(limited.codePointCount(0, limited.length)).isEqualTo(1000)
    }

    @Test
    fun `re-post trigger, wait and limit`() {
        val on = PsstWelcomeState(enabled = true, eventID = "\$orig")
        fun trigger(state: PsstWelcomeState? = on, level: Int = 50, joiner: String = "@new:x", join: Long = 2_000, latest: Long? = 1_000) =
            PsstWelcomeRepost.isTrigger(state, level, "@me:x", joiner, join, latest)
        assertThat(trigger()).isTrue()
        assertThat(trigger(latest = null)).isTrue()
        assertThat(trigger(state = PsstWelcomeState.OFF)).isFalse()
        assertThat(trigger(state = null)).isFalse()
        assertThat(trigger(level = 0)).isFalse()
        assertThat(trigger(joiner = "@me:x")).isFalse()
        assertThat(trigger(join = 900)).isFalse()

        assertThat(PsstWelcomeRepost.mayRepostNow(joinTimestamp = 2_000, latestWelcomeTimestamp = 1_000, lastOwnRepostAt = null, now = 10_000)).isTrue()
        // Someone else re-posted during the wait
        assertThat(PsstWelcomeRepost.mayRepostNow(2_000, 2_500, null, 10_000)).isFalse()
        // At most one re-post per room per 10 minutes per device
        assertThat(PsstWelcomeRepost.mayRepostNow(2_000, 1_000, lastOwnRepostAt = 9_000, now = 10_000)).isFalse()
        assertThat(PsstWelcomeRepost.mayRepostNow(2_000, 1_000, lastOwnRepostAt = 0, now = 600_000)).isTrue()

        repeat(100) { assertThat(PsstWelcomeRepost.randomDelayMs(Random(it))).isIn(5_000L..60_000L) }
        assertThat(PsstWelcomeRepost.repost(PsstWelcomeMessage("Ahoj"), "\$orig").json).isEqualTo("""{"body":"Ahoj","repost_of":"${'$'}orig","version":1}""")
        // A re-post of a re-post points to the original
        assertThat(PsstWelcomeRepost.repost(PsstWelcomeMessage("Ahoj", "\$orig"), "\$r1").repostOf).isEqualTo("\$orig")
    }

    @Test
    fun `the new member sees the newest welcome after the own join, once`() {
        val received = listOf(
            PsstReceivedWelcome("\$orig", 100, "old", null),
            PsstReceivedWelcome("\$r1", 2_000, "new", "\$orig"),
            PsstReceivedWelcome("\$r2", 3_000, "newer", "\$orig"),
        )
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = 1_500, dismissed = false)!!.eventID).isEqualTo("\$r2")
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = 5_000, dismissed = false)).isNull()
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = 1_500, dismissed = true)).isNull()
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = null, dismissed = false)).isNull()
    }

    @Test
    fun `members who were in the room when the welcome was set get no card`() {
        val received = listOf(
            PsstReceivedWelcome("\$orig", 300, "original", null),
            PsstReceivedWelcome("\$r1", 900, "re-post for a later join", "\$orig"),
        )
        // joined at 100, welcome set at 300: an existing member (or the admin who set it)
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = 100, dismissed = false, welcomeSetTimestamp = 300)).isNull()
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = 300, dismissed = false, welcomeSetTimestamp = 300)).isNull()
        // joined at 800, after the welcome was set: a new member
        assertThat(PsstWelcomeDisplay.pick(received, ownJoinTimestamp = 800, dismissed = false, welcomeSetTimestamp = 300)!!.eventID).isEqualTo("\$r1")
    }

    @Test
    fun `forwarded text post gets the source and the footer`() {
        val original = PsstJson.obj("""{"msgtype":"m.text","body":"Novinka","m.relates_to":{"rel_type":"m.thread","event_id":"${'$'}x"}}""")!!
        val from = PsstForwardedFrom(eventID = "\$p", roomID = "!c:psst.pro", via = listOf("psst.pro"))
        // The spec prints this object with "via" before "version"; with sorted keys (PsstJSON.string) "version" comes first.
        assertThat(from.json).isEqualTo("""{"event_id":"${'$'}p","room_id":"!c:psst.pro","version":1,"via":["psst.pro"]}""")
        val link = "https://psst.pro/r/!c:psst.pro/\$p?via=psst.pro"
        val content = PsstForwarding.forwardedContent(original, from, "Novinky", link)
        assertThat(PsstJson.string(content)).isEqualTo(
            """{"body":"Novinka\n\n— Novinky: https://psst.pro/r/!c:psst.pro/${'$'}p?via=psst.pro",""" +
                """"eu.macet.psst.forwarded_from":{"event_id":"${'$'}p","room_id":"!c:psst.pro","version":1,"via":["psst.pro"]},"msgtype":"m.text"}"""
        )
        assertThat(PsstForwarding.footer("K", "L")).isEqualTo("\n\n— K: L")
        assertThat(PsstForwarding.channelNameFromFooter(PsstJson.str(content["body"]))).isEqualTo("Novinky")
        assertThat(PsstForwarding.channelNameFromFooter("Novinka")).isNull()
        assertThat(PsstForwardedFrom.fromMessageContent(content)).isEqualTo(from)
        assertThat(PsstForwardedFrom.fromMessageContent(original)).isNull()
        assertThat(PsstForwardedFrom.fromMessageContent(PsstJson.obj("""{"eu.macet.psst.forwarded_from":{"event_id":"x","room_id":"!c","version":1}}"""))).isNull()
    }

    @Test
    fun `forwarded media keep their body, notices get the footer, edits forward the new text`() {
        val from = PsstForwardedFrom("\$p", "!c:psst.pro", listOf("psst.pro"))
        val image = PsstJson.obj("""{"msgtype":"m.image","body":"photo.jpg","file":{"url":"mxc://x/y"}}""")!!
        val forwardedImage = PsstForwarding.forwardedContent(image, from, "K", "L")
        assertThat(PsstJson.str(forwardedImage["body"])).isEqualTo("photo.jpg")
        assertThat(forwardedImage["file"]).isEqualTo(image["file"])
        val notice = PsstJson.obj("""{"msgtype":"m.notice","body":"N"}""")!!
        assertThat(PsstJson.str(PsstForwarding.forwardedContent(notice, from, "K", "L")["body"])).isEqualTo("N\n\n— K: L")

        val edit = PsstJson.obj("""{"msgtype":"m.text","body":"* new","m.new_content":{"msgtype":"m.text","body":"new"}}""")
        val current = PsstForwarding.currentContent(PsstJson.obj("""{"msgtype":"m.text","body":"old"}""")!!, edit)
        assertThat(PsstJson.str(current["body"])).isEqualTo("new")
        assertThat(PsstForwarding.currentContent(image, null)).isEqualTo(image)
        assertThat((PsstForwarding.currentContent(image, edit) as JsonObject)["file"]).isEqualTo(image["file"])
    }
}
