/*
 * PSST (R-2612, L2-08): checklist codec, fallback body and reaction aggregation — same cases as psst-ios
 * PsstContent Tests/ChecklistTests.swift.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

class PsstChecklistTest {
    @Test
    fun `make normalizes and deduplicates`() {
        val checklist = PsstChecklist.make("  Nákup \n", listOf("  mlieko ", "", "Mlieko", "chlieb\nčerstvý", "x".repeat(300)), allowOthersToAdd = true)!!
        assertThat(checklist.title).isEqualTo("Nákup")
        assertThat(checklist.items.map { it.text }).containsExactly("mlieko", "chlieb čerstvý", "x".repeat(PsstChecklist.MAX_ITEM_LENGTH)).inOrder()
        assertThat(checklist.items.map { it.id }.toSet()).hasSize(3)
        assertThat(checklist.items[0].id).matches("[0-9a-f]{12}")
        assertThat(PsstChecklist.make("x", listOf("  ", ""), allowOthersToAdd = false)).isNull()
        assertThat(PsstChecklist.make("x", (1..80).map { "i$it" }, false)!!.items).hasSize(PsstChecklist.MAX_ITEMS)
    }

    @Test
    fun `round trip through event json`() {
        val checklist =
            PsstChecklist(id = "abc", title = "Výlet <víkend>", items = listOf(PsstChecklist.Item("1", "Stan & spacie vaky")), allowOthersToAdd = false)
        val content = checklist.contentJsonObject
        val event = buildJsonObject {
            put("type", "m.room.message")
            put("sender", "@a:psst.pro")
            put("content", content)
        }
        assertThat(PsstChecklist.decode(event.toString())).isEqualTo(checklist)
        // content only works too
        assertThat(PsstChecklist.decode(content.toString())).isEqualTo(checklist)
        assertThat(PsstChecklist.decode(checklist.contentJson)).isEqualTo(checklist)
    }

    @Test
    fun `wire format uses snake case and namespaced key`() {
        val checklist = PsstChecklist(id = "abc", title = "T", items = listOf(PsstChecklist.Item("1", "a")), allowOthersToAdd = true)
        assertThat(checklist.extraContentJson)
            .isEqualTo("""{"eu.macet.psst.checklist":{"allow_others_to_add":true,"id":"abc","items":[{"id":"1","text":"a"}],"title":"T"}}""")
        val obj = PsstJson.obj(checklist.extraContentJson)!!
        assertThat(obj.keys).containsExactly("eu.macet.psst.checklist")
        // iOS-sent content decodes
        val ios = """{"body":"📋 T\n☐ a","eu.macet.psst.checklist":{"allow_others_to_add":true,"id":"abc","items":[{"id":"1","text":"a"}],"title":"T"},""" +
            """"format":"org.matrix.custom.html","formatted_body":"<p><strong>📋 T</strong></p><ul><li>☐ a</li></ul>","msgtype":"m.text"}"""
        assertThat(PsstChecklist.decode(ios)).isEqualTo(checklist)
        assertThat(checklist.contentJson).isEqualTo(ios)
    }

    @Test
    fun `readable fallback body`() {
        val checklist = PsstChecklist(
            id = "x",
            title = "Nákup",
            items = listOf(PsstChecklist.Item("1", "mlieko"), PsstChecklist.Item("2", "<b>chlieb</b>")),
            allowOthersToAdd = true,
        )
        assertThat(checklist.body).isEqualTo("📋 Nákup\n☐ mlieko\n☐ <b>chlieb</b>")
        assertThat(checklist.formattedBody).isEqualTo("<p><strong>📋 Nákup</strong></p><ul><li>☐ mlieko</li><li>☐ &lt;b&gt;chlieb&lt;/b&gt;</li></ul>")
        assertThat((checklist.contentJsonObject["msgtype"] as JsonPrimitive).content).isEqualTo("m.text")
        assertThat(PsstChecklist.bodyMayBeChecklist(checklist.body)).isTrue()
        assertThat(PsstChecklist.bodyMayBeChecklist("hello")).isFalse()
        val untitled = PsstChecklist(id = "x", title = "", items = listOf(PsstChecklist.Item("1", "a")), allowOthersToAdd = true)
        assertThat(untitled.body).isEqualTo("☐ a")
    }

    @Test
    fun `rejects foreign or broken content`() {
        assertThat(PsstChecklist.decode(eventJson = null)).isNull()
        assertThat(PsstChecklist.decode("not json")).isNull()
        assertThat(PsstChecklist.decode("""{"content":{"msgtype":"m.text","body":"☐ a"}}""")).isNull()
        assertThat(PsstChecklist.decode("""{"content":{"eu.macet.psst.checklist":{"id":"x","items":[]}}}""")).isNull()
        assertThat(PsstChecklist.decode("""{"content":{"eu.macet.psst.checklist":"x"}}""")).isNull()
        assertThat(PsstChecklist.decode("""{"content":{"eu.macet.psst.checklist":{"items":[{"id":"1","text":"a"}]}}}""")).isNull()
        assertThat(PsstChecklist.decode("""{"content":{"eu.macet.psst.checklist":{"id":"x","items":[{"id":"1","text":"a"},{"id":"2"}]}}}""")).isNull()
        // missing optional fields default, duplicates are dropped
        val decoded = PsstChecklist.decode("""{"content":{"eu.macet.psst.checklist":{"id":"x","items":[{"id":"1","text":"a"},{"id":"2","text":"A"}]}}}""")!!
        assertThat(decoded.items).hasSize(1)
        assertThat(decoded.allowOthersToAdd).isFalse()
        assertThat(decoded.title).isEmpty()
    }

    private val author = "@author:psst.pro"
    private val t0 = 1_000_000_000L

    private fun checklist(allowOthers: Boolean) = PsstChecklist(
        id = "c",
        title = "T",
        items = listOf(PsstChecklist.Item("1", "Mlieko"), PsstChecklist.Item("2", "Chlieb")),
        allowOthersToAdd = allowOthers,
    )

    private fun s(user: String, offsetSeconds: Long) = PsstReaction.Sender(user, t0 + offsetSeconds * 1000)

    @Test
    fun `ticks show who and when`() {
        val reactions = listOf(
            PsstReaction("✅ Mlieko", listOf(s("@b:psst.pro", 20), s("@a:psst.pro", 10))),
            PsstReaction("👍", listOf(s("@a:psst.pro", 0))),
        )
        val state = PsstChecklistAggregator.aggregate(checklist(false), author, reactions)
        assertThat(state.items[0].isDone).isTrue()
        assertThat(state.items[0].ticks.map { it.userID }).containsExactly("@a:psst.pro", "@b:psst.pro").inOrder()
        assertThat(state.items[0].isTicked("@b:psst.pro")).isTrue()
        assertThat(state.items[1].isDone).isFalse()
        assertThat(state.doneCount).isEqualTo(1)
        assertThat(state.consumedReactionKeys).containsExactly("✅ Mlieko")
    }

    @Test
    fun `tick matching is case insensitive and ignores unknown items`() {
        val reactions = listOf(PsstReaction("✅ mlieko", listOf(s("@a:psst.pro", 0))), PsstReaction("✅ Maslo", listOf(s("@a:psst.pro", 0))))
        val state = PsstChecklistAggregator.aggregate(checklist(false), author, reactions)
        assertThat(state.items[0].isDone).isTrue()
        assertThat(state.consumedReactionKeys).doesNotContain("✅ Maslo")
    }

    @Test
    fun `additions respect the setting`() {
        val reactions = listOf(
            PsstReaction("➕ Maslo", listOf(s("@other:psst.pro", 5))),
            PsstReaction("➕ Syr", listOf(s(author, 1))),
            PsstReaction("✅ Maslo", listOf(s(author, 9))),
        )
        val closed = PsstChecklistAggregator.aggregate(checklist(false), author, reactions)
        assertThat(closed.items.map { it.text }).containsExactly("Mlieko", "Chlieb", "Syr").inOrder()
        assertThat(closed.items[2].addedBy).isEqualTo(author)
        assertThat(closed.consumedReactionKeys).doesNotContain("➕ Maslo")
        assertThat(closed.consumedReactionKeys).doesNotContain("✅ Maslo")
        assertThat(closed.canAdd("@other:psst.pro")).isFalse()
        assertThat(closed.canAdd(author)).isTrue()

        val open = PsstChecklistAggregator.aggregate(checklist(true), author, reactions)
        assertThat(open.items.map { it.text }).containsExactly("Mlieko", "Chlieb", "Syr", "Maslo").inOrder()
        assertThat(open.items[3].addedBy).isEqualTo("@other:psst.pro")
        assertThat(open.items[3].isDone).isTrue()
        assertThat(open.consumedReactionKeys).containsExactly("➕ Maslo", "➕ Syr", "✅ Maslo")
    }

    @Test
    fun `duplicate additions are merged`() {
        val reactions = listOf(
            PsstReaction("➕ mlieko", listOf(s(author, 0))),
            PsstReaction("➕ Vajcia", listOf(s("@x:psst.pro", 3), s("@y:psst.pro", 2))),
        )
        val state = PsstChecklistAggregator.aggregate(checklist(true), author, reactions)
        assertThat(state.items.map { it.text }).containsExactly("Mlieko", "Chlieb", "Vajcia").inOrder()
        assertThat(state.items[2].addedBy).isEqualTo("@y:psst.pro")
        assertThat(state.consumedReactionKeys).contains("➕ mlieko")
    }

    @Test
    fun `add reaction key validation`() {
        val state = PsstChecklistAggregator.aggregate(checklist(false), author, emptyList())
        assertThat(state.addReactionKey("  Maslo ", author)).isEqualTo("➕ Maslo")
        assertThat(state.addReactionKey("mlieko", author)).isNull()
        assertThat(state.addReactionKey("  ", author)).isNull()
        assertThat(state.addReactionKey("Maslo", "@other:psst.pro")).isNull()
        assertThat(state.items[0].tickKey).isEqualTo("✅ Mlieko")
        assertThat(state.items[0].addKey).isEqualTo("➕ Mlieko")
    }

    @Test
    fun `emoji are not split by the length caps`() {
        val text = PsstChecklist.normalizedItemText("😀".repeat(150))
        assertThat(text.codePointCount(0, text.length)).isEqualTo(PsstChecklist.MAX_ITEM_LENGTH)
        assertThat(text.length).isEqualTo(PsstChecklist.MAX_ITEM_LENGTH * 2)
        assertThat((PsstChecklist.make("t", listOf("a"), true)!!.contentJsonObject["eu.macet.psst.checklist"] as JsonObject)["items"])
            .isInstanceOf(JsonArray::class.java)
    }
}
