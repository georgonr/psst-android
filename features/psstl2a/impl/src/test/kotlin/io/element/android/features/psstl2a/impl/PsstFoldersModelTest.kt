/*
 * PSST (R-2612, L2-11)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstl2a.api.R
import io.element.android.features.psstl2a.impl.organize.PsstFoldersModel
import io.element.android.libraries.psstl2a.PsstChatInfo
import io.element.android.libraries.psstl2a.PsstFolder
import io.element.android.libraries.psstl2a.PsstFolderSet
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PsstFoldersModelTest {
    private val iosJson = """{"folders":[{"exclude":{"muted":true,"read":false,"room_ids":["!b:psst.pro"]},"id":"6F0","include":{"channels":false,""" +
        """"direct":false,"groups":true,"room_ids":["!a:psst.pro"]},"name":"Work","emoji":"💼"}],"version":1}"""

    private val chats = listOf(
        PsstChatInfo(id = "!a:psst.pro", name = "Alice", kind = PsstChatInfo.Kind.DIRECT),
        PsstChatInfo(id = "!b:psst.pro", name = "Team", kind = PsstChatInfo.Kind.GROUP),
        PsstChatInfo(id = "!c:psst.pro", name = "Family", kind = PsstChatInfo.Kind.GROUP, isMuted = true),
        PsstChatInfo(id = "!d:psst.pro", name = "News", kind = PsstChatInfo.Kind.GROUP, isUnread = true),
        PsstChatInfo(id = "!s:psst.pro", name = "Saved", kind = PsstChatInfo.Kind.GROUP),
    )

    private fun TestScope.model(persist: suspend (String) -> Boolean = { true }) = PsstFoldersModel(this, persist)

    @Test
    fun `account data from iOS selects the rooms of the folder`() = runTest {
        val model = model()
        model.updateChats(chats)
        model.savedRoomId = "!s:psst.pro"
        model.applyRemote(iosJson)
        assertThat(model.folders.single().title).isEqualTo("💼 Work")
        assertThat(model.filterRoomIds.value).isNull()
        model.select("6F0")
        // included !a (DM), groups except excluded !b, muted !c, and the Saved room
        assertThat(model.filterRoomIds.value).containsExactly("!a:psst.pro", "!d:psst.pro")
        model.select(null)
        assertThat(model.filterRoomIds.value).isNull()
    }

    @Test
    fun `channels are classified and matched by the channel rule`() = runTest {
        val model = model()
        model.updateChats(chats)
        model.applyRemote(PsstFolderSet(folders = listOf(PsstFolder(id = "c", name = "Channels", includeChannels = true))).encoded())
        model.select("c")
        assertThat(model.filterRoomIds.value).isEmpty()
        model.setChannelIds(setOf("!d:psst.pro"))
        assertThat(model.filterRoomIds.value).containsExactly("!d:psst.pro")
        assertThat(model.unreadCount(model.folders.single())).isEqualTo(1)
    }

    @Test
    fun `a change is written to the account data and reverted when that fails`() = runTest {
        val written = mutableListOf<String>()
        var ok = true
        val model = model {
            written += it
            ok
        }
        model.save(PsstFolder(id = "x", name = "People", includeDirect = true))
        advanceUntilIdle()
        assertThat(written.single()).isEqualTo(PsstFolderSet(folders = listOf(PsstFolder(id = "x", name = "People", includeDirect = true))).encoded())
        ok = false
        model.delete("x")
        assertThat(model.folders).isEmpty()
        advanceUntilIdle()
        assertThat(model.folders.map { it.id }).containsExactly("x")
        assertThat(model.error.value).isEqualTo(R.string.psst_folders_save_failed)
    }

    @Test
    fun `remote echoes are ignored while a local write is pending`() = runTest {
        val model = model {
            kotlinx.coroutines.delay(1000)
            true
        }
        model.save(PsstFolder(id = "x", name = "People", includeDirect = true))
        model.applyRemote(null)
        assertThat(model.folders.map { it.id }).containsExactly("x")
        advanceUntilIdle()
        model.applyRemote(null)
        assertThat(model.folders).isEmpty()
    }

    @Test
    fun `a folder set of a newer version is shown but never overwritten`() = runTest {
        val written = mutableListOf<String>()
        val model = model {
            written += it
            true
        }
        model.applyRemote(iosJson.replace("\"version\":1", "\"version\":2"))
        assertThat(model.isReadOnly).isTrue()
        model.delete("6F0")
        advanceUntilIdle()
        assertThat(written).isEmpty()
        assertThat(model.folders).hasSize(1)
        assertThat(model.error.value).isEqualTo(R.string.psst_folders_read_only)
    }

    @Test
    fun `move and suggestions`() = runTest {
        val model = model()
        model.applyRemote(
            PsstFolderSet(
                folders = listOf(
                    PsstFolder(id = "1", name = "Unread", includeDirect = true),
                    PsstFolder(id = "2", name = "B", includeGroups = true),
                )
            ).encoded()
        )
        model.move(0, 1)
        assertThat(model.folders.map { it.id }).containsExactly("2", "1").inOrder()
        model.move(1, -1)
        assertThat(model.folders.map { it.id }).containsExactly("1", "2").inOrder()
        val suggestions = model.suggestions("Unread", "People", "Groups", "Channels")
        assertThat(suggestions.map { it.name }).containsExactly("People", "Groups", "Channels").inOrder()
        model.addSuggestion(suggestions.first())
        assertThat(model.folders.last().name).isEqualTo("People")
        assertThat(model.folders.last().id).isNotEqualTo("suggested.direct")
    }

    @Test
    fun `selection is dropped when the folder disappears remotely`() = runTest {
        val model = model()
        model.updateChats(chats)
        model.applyRemote(iosJson)
        model.select("6F0")
        model.applyRemote("""{"folders":[],"version":1}""")
        assertThat(model.selectedFolderId.value).isNull()
        assertThat(model.filterRoomIds.value).isNull()
    }
}
