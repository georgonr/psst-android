/*
 * PSST (R-2612, L2-04): topic codecs, merge / tab order — same cases and JSON as psst-ios PsstRooms Tests/TopicTests.swift.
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

class PsstTopicsTest {
    private fun event(content: JsonObject) = PsstJson.string(buildJsonObject { put("content", content) })
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.content

    @Test
    fun `root has readable body`() {
        val content = PsstTopicCodec.rootContent("  Výlet\ndo Tatier ")
        assertThat(content.str("msgtype")).isEqualTo("m.text")
        assertThat(content.str("body")).isEqualTo("📌 Výlet do Tatier")
        assertThat(PsstJson.string(content))
            .isEqualTo("""{"body":"📌 Výlet do Tatier","eu.macet.psst.topic":{"closed":false,"title":"Výlet do Tatier"},"msgtype":"m.text"}""")
        val parsed = PsstTopicCodec.parse(event(content), null)!!
        assertThat(parsed.title).isEqualTo("Výlet do Tatier")
        assertThat(parsed.closed).isFalse()
    }

    @Test
    fun `edit renames and closes`() {
        val root = event(PsstTopicCodec.rootContent("Starý"))
        val edit = PsstTopicCodec.editContent(rootEventID = "\$r", title = "Nový", closed = true)
        assertThat(edit.str("body")).isEqualTo("* 🔒 Nový")
        assertThat(PsstJson.string(edit)).isEqualTo(
            """{"body":"* 🔒 Nový","m.new_content":{"body":"🔒 Nový","eu.macet.psst.topic":{"closed":true,"title":"Nový"},"msgtype":"m.text"},""" +
                """"m.relates_to":{"event_id":"${'$'}r","rel_type":"m.replace"},"msgtype":"m.text"}"""
        )
        val parsed = PsstTopicCodec.parse(root, event(edit))!!
        assertThat(parsed).isEqualTo(PsstTopicFields("Nový", true))
        // An edit of a non-topic message doesn't make it a topic
        assertThat(PsstTopicCodec.parse("""{"content":{"msgtype":"m.text","body":"hi"}}""", event(edit))).isNull()
        // Empty titles are not topics; a broken edit falls back to the original
        assertThat(PsstTopicCodec.parse("""{"content":{"eu.macet.psst.topic":{"title":"  "}}}""", null)).isNull()
        assertThat(PsstTopicCodec.parse(root, "garbage")).isEqualTo(PsstTopicFields("Starý", false))
        assertThat(PsstTopicCodec.parse(null, null)).isNull()
        assertThat(PsstTopicCodec.normalizedTitle("a".repeat(200)).length).isEqualTo(PsstTopicCodec.MAX_TITLE_LENGTH)
    }

    @Test
    fun `topics state round trip`() {
        val state = PsstTopicsState(enabled = true).settingClosed(true, "\$a").settingClosed(true, "\$b")
        assertThat(state.json).isEqualTo("""{"closed":["${'$'}a","${'$'}b"],"enabled":true}""")
        assertThat(PsstTopicsState.fromJson(state.json)).isEqualTo(state)
        assertThat(state.settingClosed(false, "\$a").closed).containsExactly("\$b")
        assertThat(PsstTopicsState.fromJson("{}")).isEqualTo(PsstTopicsState(enabled = false))
        assertThat(PsstTopicsState.fromJson(null)).isEqualTo(PsstTopicsState(enabled = false))
        assertThat(
            PsstTopicsState.fromJson("""{"enabled":1,"closed":["${'$'}x", 3, "nope"]}""")
        ).isEqualTo(PsstTopicsState(enabled = true, closed = listOf("\$x")))
        assertThat(PsstTopicsState(enabled = false).json).isEqualTo("""{"enabled":false}""")
    }

    @Test
    fun `observation from timeline item`() {
        val root = event(PsstTopicCodec.rootContent("Fotky"))
        val t = 100_000L
        val obs = PsstTopicObservation.parse("\$r", "@a:x", t, root, null, replyCount = 3, latestReplyAt = t + 10_000)
        assertThat(obs).isEqualTo(PsstTopicObservation("\$r", "@a:x", t, "Fotky", false, 3, t + 10_000))
        assertThat(PsstTopicObservation.parse("\$r", "@a:x", t, """{"content":{"body":"x"}}""", null, 0, null)).isNull()
    }

    @Test
    fun `merge keeps known topics and orders tabs`() {
        val t = 1_000_000L
        val cached = listOf(
            PsstTopic("\$old", "Old", senderID = "@a", createdAt = t - 100_000),
            PsstTopic("\$r", "Stale title", senderID = "@a", createdAt = t),
        )
        val observed = listOf(
            PsstTopicObservation("\$r", "@a", t, "Fresh", false, replyCount = 5, latestReplyAt = t + 50_000),
            PsstTopicObservation("\$closed", "@b", t + 500_000, "Done", true),
            PsstTopicObservation("\$admin", "@b", t + 400_000, "Locked", false),
        )
        val merged = PsstTopicMerge.merge(cached, observed, PsstTopicsState(enabled = true, closed = listOf("\$admin")))
        assertThat(merged.map { it.rootEventID }).containsExactly("\$r", "\$old", "\$closed", "\$admin").inOrder()
        assertThat(merged[0].title).isEqualTo("Fresh")
        assertThat(merged[0].replyCount).isEqualTo(5)
        assertThat(merged[3].closedByAdmin && !merged[3].closedByAuthor).isTrue()
        assertThat(merged[2].closedByAuthor).isTrue()
    }
}
