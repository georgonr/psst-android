/*
 * PSST (R-2612, L2-10, L2-11, L2-12): folder rules and codec, Saved messages record / race resolution / copied
 * contents, no-forwarding codec — same cases and JSON as psst-ios PsstOrganize Tests/FolderTests.swift and
 * SavedAndNoForwardTests.swift.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test

class PsstOrganizeTest {
    private val dm = PsstChatInfo("!dm:x", "Anna", PsstChatInfo.Kind.DIRECT)
    private val dmUnread = PsstChatInfo("!dm2:x", "Boss", PsstChatInfo.Kind.DIRECT, isUnread = true)
    private val group = PsstChatInfo("!g:x", "Team", PsstChatInfo.Kind.GROUP, isUnread = true)
    private val mutedGroup = PsstChatInfo("!g2:x", "Family", PsstChatInfo.Kind.GROUP, isMuted = true)
    private val channel = PsstChatInfo("!c:x", "News", PsstChatInfo.Kind.CHANNEL)
    private val saved = PsstChatInfo("!s:x", "Saved", PsstChatInfo.Kind.SAVED)
    private val invite = PsstChatInfo("!i:x", "Invite", PsstChatInfo.Kind.GROUP, isJoined = false)
    private val all = listOf(dm, dmUnread, group, mutedGroup, channel, saved, invite)

    // region folder rules

    @Test
    fun `type rules`() {
        assertThat(PsstFolder(name = "DMs", includeDirect = true).roomIDs(all)).containsExactly("!dm:x", "!dm2:x")
        assertThat(PsstFolder(name = "G", includeGroups = true).roomIDs(all)).containsExactly("!g:x", "!g2:x")
        assertThat(PsstFolder(name = "C", includeChannels = true).roomIDs(all)).containsExactly("!c:x")
    }

    @Test
    fun `saved room and invites only explicitly`() {
        val everything = PsstFolder(name = "E", includeDirect = true, includeGroups = true, includeChannels = true)
        assertThat(everything.contains(saved)).isFalse()
        assertThat(everything.contains(invite)).isFalse()
        assertThat(PsstFolder(name = "S", includedRoomIDs = listOf("!s:x")).contains(saved)).isTrue()
        assertThat(PsstFolder(name = "I", includedRoomIDs = listOf("!i:x")).contains(invite)).isFalse()
    }

    @Test
    fun `explicit include and exclude win`() {
        val work = PsstFolder(name = "Work", includedRoomIDs = listOf("!dm2:x"), includeGroups = true, excludedRoomIDs = listOf("!g2:x"))
        assertThat(work.roomIDs(all)).containsExactly("!dm2:x", "!g:x")
        val both = PsstFolder(name = "B", includedRoomIDs = listOf("!dm:x"), excludedRoomIDs = listOf("!dm:x"))
        assertThat(both.roomIDs(all)).isEmpty()
    }

    @Test
    fun `exclude read and muted apply to all candidates`() {
        val unread = PsstFolder(name = "U", includedRoomIDs = listOf("!dm:x"), includeGroups = true, excludeRead = true)
        assertThat(unread.roomIDs(all)).containsExactly("!g:x")
        val notMuted = PsstFolder(name = "M", includeGroups = true, excludeMuted = true)
        assertThat(notMuted.roomIDs(all)).containsExactly("!g:x")
    }

    @Test
    fun validity() {
        assertThat(PsstFolder(name = "  ", includeDirect = true).isValid).isFalse()
        assertThat(PsstFolder(name = "Empty").isValid).isFalse()
        assertThat(PsstFolder(name = "One", includedRoomIDs = listOf("!a:x")).isValid).isTrue()
        assertThat(PsstFolder(name = "Work", emoji = "💼").title).isEqualTo("💼 Work")
        assertThat(PsstFolder(name = "Work").title).isEqualTo("Work")
    }

    // endregion

    // region folder codec

    @Test
    fun `folder round trip`() {
        val set = PsstFolderSet(
            folders = listOf(
                PsstFolder(
                    id = "a",
                    name = "Work",
                    emoji = "💼",
                    includedRoomIDs = listOf("!1:x"),
                    includeGroups = true,
                    excludedRoomIDs = listOf("!2:x"),
                    excludeMuted = true,
                ),
                PsstFolder(id = "b", name = "Unread", includeDirect = true, includeChannels = true, excludeRead = true),
            )
        )
        val json = set.encoded()
        assertThat(PsstFolderSet.decode(json)).isEqualTo(set)
        assertThat(PsstFolderSet.decode(json)!!.folders.map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(PsstFolderSet.decode(json)!!.encoded()).isEqualTo(json)
    }

    @Test
    fun `folder wire format`() {
        val json = PsstFolderSet(folders = listOf(PsstFolder(id = "a", name = "W", includedRoomIDs = listOf("!1:x"), includeGroups = true))).encoded()
        assertThat(json).isEqualTo(
            """{"folders":[{"exclude":{"muted":false,"read":false,"room_ids":[]},"id":"a",""" +
                """"include":{"channels":false,"direct":false,"groups":true,"room_ids":["!1:x"]},"name":"W"}],"version":1}"""
        )
        val obj = PsstJson.obj(json)!!
        val folder = (obj["folders"] as JsonArray).first() as JsonObject
        assertThat(folder.keys).containsExactly("id", "name", "include", "exclude")
        assertThat(PsstFolder(name = "x").id).matches("[0-9A-F-]{36}")
    }

    @Test
    fun `tolerant decoding`() {
        val json = """
            {"version":1,"extra":true,"folders":[
              {"id":"a","name":"A","include":{"room_ids":["!1:x","!1:x","not-a-room",5],"direct":1},"future":"x"},
              {"id":"a","name":"Duplicate"},
              {"name":"No id"},
              "garbage",
              {"id":"b","name":"B","emoji":""}
            ]}
        """.trimIndent()
        val set = PsstFolderSet.decode(json)!!
        assertThat(set.folders.map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(set.folders[0].includedRoomIDs).containsExactly("!1:x")
        assertThat(set.folders[0].includeDirect).isTrue()
        assertThat(set.folders[1].emoji).isNull()
        assertThat(set.isReadOnly).isFalse()
    }

    @Test
    fun `newer version is read only`() {
        val set = PsstFolderSet.decode("""{"version":2,"folders":[{"id":"a","name":"A"}]}""")!!
        assertThat(set.isReadOnly).isTrue()
        assertThat(set.folders).hasSize(1)
        assertThat(set.encoded()).contains("\"version\":2")
    }

    @Test
    fun `invalid documents`() {
        assertThat(PsstFolderSet.decode("nope")).isNull()
        assertThat(PsstFolderSet.decode("""{"version":1}""")).isNull()
        assertThat(PsstFolderSet.decode(null)).isNull()
    }

    @Test
    fun editing() {
        var set = PsstFolderSet(folders = listOf("a", "b", "c").map { PsstFolder(id = it, name = it, includeDirect = true) })
        set = set.move(listOf(0), 3)
        assertThat(set.folders.map { it.id }).containsExactly("b", "c", "a").inOrder()
        set = set.move(listOf(2), 0)
        assertThat(set.folders.map { it.id }).containsExactly("a", "b", "c").inOrder()
        set = set.upsert(PsstFolder(id = "b", name = "B2", includeDirect = true))
        assertThat(set.folders[1].name).isEqualTo("B2")
        set = set.delete("a")
        assertThat(set.folders.map { it.id }).containsExactly("b", "c").inOrder()
        set = set.copy(folders = listOf(set.folders[0].copy(includedRoomIDs = listOf("!gone:x", "!here:x"))) + set.folders.drop(1))
        set = set.prune(setOf("!gone:x"))
        assertThat(set.folders[0].includedRoomIDs).containsExactly("!here:x")

        var full = PsstFolderSet(folders = (0 until PsstFolderSet.MAXIMUM_FOLDER_COUNT).map { PsstFolder(id = "$it", name = "$it", includeDirect = true) })
        full = full.upsert(PsstFolder(id = "extra", name = "x", includeDirect = true))
        assertThat(full.folders).hasSize(PsstFolderSet.MAXIMUM_FOLDER_COUNT)
    }

    // endregion

    // region saved messages

    @Test
    fun `saved record round trip`() {
        val record = PsstSavedMessagesRecord("!s:psst.pro", 1_764_000_000_000)
        val json = record.encoded()
        assertThat(json).isEqualTo("""{"created_ts":1764000000000,"room_id":"!s:psst.pro","version":1}""")
        assertThat(PsstSavedMessagesRecord.decode(json)).isEqualTo(record)
    }

    @Test
    fun `invalid saved records`() {
        assertThat(PsstSavedMessagesRecord.decode(null)).isNull()
        assertThat(PsstSavedMessagesRecord.decode("{}")).isNull()
        assertThat(PsstSavedMessagesRecord.decode("garbage")).isNull()
        assertThat(PsstSavedMessagesRecord.decode("""{"room_id":"#alias:x"}""")).isNull()
        assertThat(PsstSavedMessagesRecord.decode("""{"room_id":"!a:x"}""")!!.createdTimestamp).isEqualTo(0)
    }

    @Test
    fun `oldest wins then smaller id`() {
        val a = PsstSavedMessagesRecord("!b:x", 100)
        val b = PsstSavedMessagesRecord("!a:x", 200)
        assertThat(PsstSavedMessagesRecord.winner(a, b)).isEqualTo(a)
        assertThat(PsstSavedMessagesRecord.winner(b, a)).isEqualTo(a)
        val c = PsstSavedMessagesRecord("!a:x", 100)
        assertThat(PsstSavedMessagesRecord.winner(a, c)).isEqualTo(c)
        assertThat(PsstSavedMessagesRecord.winner(c, a)).isEqualTo(c)
    }

    @Test
    fun resolution() {
        val older = PsstSavedMessagesRecord("!old:x", 100)
        val newer = PsstSavedMessagesRecord("!new:x", 200)
        assertThat(PsstSavedMessagesResolution.resolve(null, null)).isEqualTo(PsstSavedMessagesResolution.Create)
        assertThat(PsstSavedMessagesResolution.resolve(older, null)).isEqualTo(PsstSavedMessagesResolution.Use(older))
        assertThat(PsstSavedMessagesResolution.resolve(null, newer)).isEqualTo(PsstSavedMessagesResolution.UseAndWrite(newer))
        assertThat(PsstSavedMessagesResolution.resolve(older, older)).isEqualTo(PsstSavedMessagesResolution.Use(older))
        assertThat(PsstSavedMessagesResolution.resolve(older, newer)).isEqualTo(PsstSavedMessagesResolution.Use(older))
        assertThat(PsstSavedMessagesResolution.resolve(newer, older)).isEqualTo(PsstSavedMessagesResolution.UseAndWrite(older))
        assertThat(PsstSavedMessagesResolution.Create.recordOrNull).isNull()
    }

    @Test
    fun `both devices converge`() {
        val a = PsstSavedMessagesRecord("!a:x", 100)
        val b = PsstSavedMessagesRecord("!b:x", 150)
        for (firstWriter in listOf(a, b)) {
            var server: PsstSavedMessagesRecord? = firstWriter
            repeat(3) {
                for (local in listOf(a, b)) {
                    val resolution = PsstSavedMessagesResolution.resolve(server, local)
                    if (resolution is PsstSavedMessagesResolution.UseAndWrite) server = resolution.record
                }
            }
            assertThat(server).isEqualTo(a)
        }
    }

    private val source = PsstSavedMessageSource("!r:x", "Team", "\$e", "@anna:x", "Anna", 1_764_331_200_000)

    @Test
    fun `quote has readable fallback body`() {
        val attribution = "${source.displaySender} · ${source.roomName} · Nov 28, 2026, 12:00 PM"
        val content = PsstSavedMessageContent.quote("Hello <b>\n\nsecond", source, attribution)
        assertThat((content["msgtype"] as JsonPrimitive).content).isEqualTo("m.text")
        assertThat((content["body"] as JsonPrimitive).content).startsWith("> Hello <b>\n>\n> second\n\n— Anna · Team · ")
        assertThat((content["formatted_body"] as JsonPrimitive).content).startsWith("<blockquote>Hello &lt;b&gt;<br><br>second</blockquote><p>— Anna · Team · ")
        assertThat((content["format"] as JsonPrimitive).content).isEqualTo("org.matrix.custom.html")
        val meta = content[PsstSavedMessageContent.SOURCE_KEY] as JsonObject
        assertThat((meta["room_id"] as JsonPrimitive).content).isEqualTo("!r:x")
        assertThat((meta["event_id"] as JsonPrimitive).content).isEqualTo("\$e")
        assertThat((meta["origin_server_ts"] as JsonPrimitive).long).isEqualTo(1_764_331_200_000)
        assertThat(PsstSavedMessageContent.json(content)).contains(""""msgtype":"m.text"""")
    }

    @Test
    fun `media attribution is a notice`() {
        val content = PsstSavedMessageContent.mediaAttribution(source, "Anna · Team · x")
        assertThat((content["msgtype"] as JsonPrimitive).content).isEqualTo("m.notice")
        assertThat((content["body"] as JsonPrimitive).content).startsWith("↑ Anna · Team · ")
        assertThat(source.copy(eventID = null).metadata.keys).containsExactly("room_id", "sender", "origin_server_ts")
    }

    @Test
    fun `sender id when no name`() {
        assertThat(source.copy(senderName = "").displaySender).isEqualTo("@anna:x")
    }

    // endregion

    // region no forwarding

    @Test
    fun `no forward codec`() {
        assertThat(PsstNoForwardContent.isEnabled("""{"enabled":true}""")).isTrue()
        assertThat(PsstNoForwardContent.isEnabled("""{"enabled":1}""")).isTrue()
        assertThat(PsstNoForwardContent.isEnabled("""{"enabled":false}""")).isFalse()
        assertThat(PsstNoForwardContent.isEnabled("{}")).isFalse()
        assertThat(PsstNoForwardContent.isEnabled(json = null)).isFalse()
        assertThat(PsstNoForwardContent.isEnabled("garbage")).isFalse()
        assertThat(PsstNoForwardContent.isEnabled("""{"enabled":"true"}""")).isFalse()
        for (enabled in listOf(true, false)) {
            assertThat(PsstNoForwardContent.isEnabled(PsstNoForwardContent.json(enabled))).isEqualTo(enabled)
        }
    }

    @Test
    fun `no forward policy`() {
        for (action in PsstRestrictedAction.entries) {
            assertThat(PsstNoForwardPolicy.isAllowed(action, noForward = true)).isFalse()
            assertThat(PsstNoForwardPolicy.isAllowed(action, noForward = false)).isTrue()
        }
    }

    // endregion
}
