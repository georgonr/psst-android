/*
 * PSST (R-2612, L2-10, L2-11): session-wide state of the home screen additions — folders and the pinned Saved row.
 * The SDK has no observer for custom global account data, so the account data is re-read from the local store
 * (filled by the sync) every 30 s while the room list is shown and after every write (same as iOS).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.organize

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstl2a.api.PsstSavedMessagesService
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.RoomNotificationMode
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.matrix.api.roomlist.RoomSummary
import io.element.android.libraries.psstl2a.PsstChannelState
import io.element.android.libraries.psstl2a.PsstChatInfo
import io.element.android.libraries.psstl2a.PsstOrganizeEventType
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Maps the room list summaries to what the folder rules need (spaces, invites and tombstoned rooms are left out). */
internal fun RoomSummary.toPsstChatInfo(): PsstChatInfo? {
    if (info.isSpace || info.successorRoom != null) return null
    return PsstChatInfo(
        id = roomId.value,
        name = info.name ?: roomId.value,
        kind = if (info.isDirect) PsstChatInfo.Kind.DIRECT else PsstChatInfo.Kind.GROUP,
        isUnread = info.numUnreadNotifications > 0 || info.numUnreadMentions > 0 || info.isMarkedUnread,
        isMuted = info.userDefinedNotificationMode == RoomNotificationMode.MUTE,
        isJoined = info.currentUserMembership == CurrentUserMembership.JOINED,
    )
}

@SingleIn(SessionScope::class)
@Inject
class PsstHomeController(
    private val matrixClient: MatrixClient,
    private val matrixService: PsstL2aMatrixService,
    val saved: PsstSavedMessagesService,
) {
    private val scope = matrixClient.sessionCoroutineScope
    val folders = PsstFoldersModel(scope) { json ->
        matrixService.setAccountData(PsstOrganizeEventType.FOLDERS, json).isSuccess
    }

    private val _joinedRoomIds = MutableStateFlow<Set<String>>(emptySet())
    val joinedRoomIds: StateFlow<Set<String>> = _joinedRoomIds.asStateFlow()

    private val watchedChannels = ConcurrentHashMap.newKeySet<String>()
    private val channelIds = MutableStateFlow<Set<String>>(emptySet())
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            matrixClient.roomListService.allRooms.summaries.collect { summaries ->
                val chats = summaries.mapNotNull { it.toPsstChatInfo() }
                _joinedRoomIds.value = chats.filter { it.isJoined }.mapTo(HashSet()) { it.id }
                folders.updateChats(chats)
                watchChannelsIfNeeded()
            }
        }
        scope.launch { saved.savedRoomId.collect { folders.savedRoomId = it?.value } }
        scope.launch { channelIds.collect { folders.setChannelIds(it) } }
    }

    suspend fun refresh() {
        folders.applyRemote(matrixService.accountData(PsstOrganizeEventType.FOLDERS))
        saved.refresh()
        watchChannelsIfNeeded()
    }

    /** Which rooms are channels (`eu.macet.psst.channel` state) — only checked once a folder uses the channel rule. */
    private fun watchChannelsIfNeeded() {
        if (!folders.usesChannelRule) return
        for (chat in folders.chats.value) {
            if (chat.kind != PsstChatInfo.Kind.GROUP && chat.kind != PsstChatInfo.Kind.CHANNEL) continue
            if (!watchedChannels.add(chat.id)) continue
            scope.launch {
                matrixService.stateContentFlow(RoomId(chat.id), PsstRoomsEventType.CHANNEL).collect { json ->
                    val isChannel = PsstChannelState.fromJson(json) != null
                    channelIds.update { if (isChannel) it + chat.id else it - chat.id }
                }
            }
        }
    }
}
