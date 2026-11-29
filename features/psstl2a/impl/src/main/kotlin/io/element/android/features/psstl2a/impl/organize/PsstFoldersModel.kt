/*
 * PSST (R-2612, L2-11): the folder tabs and their account data `eu.macet.psst.folders` (port of iOS
 * PsstFoldersModel). The home screen feeds the joined rooms ([updateChats]) and the account data ([applyRemote]);
 * [filterRoomIds] is what the room list shows (null = "All"), combined with the usual filter chips by the room list
 * (Rust SDK `identifiers` filter).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.organize

import androidx.annotation.StringRes
import io.element.android.features.psstl2a.api.R
import io.element.android.libraries.psstl2a.PsstChatInfo
import io.element.android.libraries.psstl2a.PsstFolder
import io.element.android.libraries.psstl2a.PsstFolderSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class PsstFoldersModel(
    private val scope: CoroutineScope,
    /** Writes the encoded folder set to the account data; returns success. */
    private val persist: suspend (String) -> Boolean,
) {
    private val _folderSet = MutableStateFlow(PsstFolderSet())
    val folderSet: StateFlow<PsstFolderSet> = _folderSet.asStateFlow()

    private val _selectedFolderId = MutableStateFlow<String?>(null)
    val selectedFolderId: StateFlow<String?> = _selectedFolderId.asStateFlow()

    private val _chats = MutableStateFlow<List<PsstChatInfo>>(emptyList())
    val chats: StateFlow<List<PsstChatInfo>> = _chats.asStateFlow()

    private val _filterRoomIds = MutableStateFlow<Set<String>?>(null)
    val filterRoomIds: StateFlow<Set<String>?> = _filterRoomIds.asStateFlow()

    private val _error = MutableStateFlow<Int?>(null)
    val error: StateFlow<Int?> = _error.asStateFlow()

    private var rawChats: List<PsstChatInfo> = emptyList()
    private var channelIds: Set<String> = emptySet()
    private var pendingLocalWrites = 0

    var savedRoomId: String? = null
        set(value) {
            if (field != value) {
                field = value
                reclassify()
            }
        }

    val folders: List<PsstFolder> get() = _folderSet.value.folders
    val isReadOnly: Boolean get() = _folderSet.value.isReadOnly
    val usesChannelRule: Boolean get() = folders.any { it.usesChannelRule }

    fun select(folderId: String?) {
        _selectedFolderId.value = folderId?.takeIf { id -> folders.any { it.id == id } }
        recomputeFilter()
    }

    fun unreadCount(folder: PsstFolder): Int = _chats.value.count { it.isUnread && folder.contains(it) }

    fun chatCount(folder: PsstFolder): Int = _chats.value.count { folder.contains(it) }

    /** The joined rooms of the room list (kind GROUP for every non-DM room; channels come from [setChannelIds]). */
    fun updateChats(newChats: List<PsstChatInfo>) {
        rawChats = newChats
        reclassify()
    }

    fun setChannelIds(ids: Set<String>) {
        if (ids == channelIds) return
        channelIds = ids
        reclassify()
    }

    /** The account data content (null = none). Ignored while a local change is being written. */
    fun applyRemote(json: String?) {
        if (pendingLocalWrites > 0) return
        val decoded = PsstFolderSet.decode(json) ?: PsstFolderSet()
        if (decoded == _folderSet.value) return
        _folderSet.value = decoded
        if (_selectedFolderId.value != null && decoded.folders.none { it.id == _selectedFolderId.value }) {
            _selectedFolderId.value = null
        }
        recomputeFilter()
    }

    fun save(folder: PsstFolder) = commit(_folderSet.value.upsert(folder))

    fun delete(id: String) {
        if (_selectedFolderId.value == id) _selectedFolderId.value = null
        commit(_folderSet.value.delete(id))
    }

    /** Moves the folder at [index] one place left (-1) or right (+1). */
    fun move(index: Int, by: Int) {
        val target = index + by
        if (index !in folders.indices || target !in folders.indices) return
        commit(_folderSet.value.move(listOf(index), if (by > 0) target + 1 else target))
    }

    fun dismissError() {
        _error.value = null
    }

    /** Telegram-like suggestions offered while they are not there yet (names given by the caller, localized). */
    fun suggestions(unread: String, direct: String, groups: String, channels: String): List<PsstFolder> {
        val all = listOf(
            PsstFolder(id = "suggested.unread", name = unread, includeDirect = true, includeGroups = true, includeChannels = true, excludeRead = true),
            PsstFolder(id = "suggested.direct", name = direct, includeDirect = true),
            PsstFolder(id = "suggested.groups", name = groups, includeGroups = true),
            PsstFolder(id = "suggested.channels", name = channels, includeChannels = true),
        )
        val existing = folders.map { it.name.lowercase() }.toSet()
        return all.filter { it.name.lowercase() !in existing }
    }

    fun addSuggestion(suggestion: PsstFolder) = save(suggestion.copy(id = UUID.randomUUID().toString().uppercase()))

    private fun commit(set: PsstFolderSet) {
        if (_folderSet.value.isReadOnly) {
            fail(R.string.psst_folders_read_only)
            return
        }
        val previous = _folderSet.value
        _folderSet.value = set
        recomputeFilter()
        pendingLocalWrites++
        val json = set.encoded()
        scope.launch {
            val ok = persist(json)
            pendingLocalWrites--
            if (!ok) {
                _folderSet.value = previous
                recomputeFilter()
                fail(R.string.psst_folders_save_failed)
            }
        }
    }

    private fun fail(@StringRes message: Int) {
        _error.value = message
    }

    private fun reclassify() {
        _chats.value = rawChats.map { chat ->
            when {
                chat.id == savedRoomId -> chat.copy(kind = PsstChatInfo.Kind.SAVED)
                chat.kind == PsstChatInfo.Kind.GROUP && chat.id in channelIds -> chat.copy(kind = PsstChatInfo.Kind.CHANNEL)
                else -> chat
            }
        }
        recomputeFilter()
    }

    private fun recomputeFilter() {
        val folder = _selectedFolderId.value?.let { id -> folders.firstOrNull { it.id == id } }
        _filterRoomIds.value = folder?.roomIDs(_chats.value)
    }
}
