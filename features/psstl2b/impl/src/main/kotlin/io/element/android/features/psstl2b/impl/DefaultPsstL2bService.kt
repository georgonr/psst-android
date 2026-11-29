/*
 * PSST (R-2612): the session service of the psst L2 features (see PsstL2bService). Registers itself in PsstL2bRegistry so
 * that PsstL2bActivity (outside the session graph) reaches the same state.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl

import android.content.Context
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstl2b.api.PsstL2bService
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.contacts.MatrixPrivateStoreBackend
import io.element.android.features.psstl2b.impl.history.MatrixHistoryServer
import io.element.android.features.psstl2b.impl.history.PrefsHistoryLocalStore
import io.element.android.features.psstl2b.impl.schedule.ScheduleEngines
import io.element.android.features.psstl2b.impl.search.SqlCipherMessageSearchStore
import io.element.android.features.psstl2b.impl.search.TimelineIndexing
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.room.psst.PsstCredentialsProvider
import io.element.android.libraries.matrix.api.room.psst.PsstRoomSettingsService
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.Timeline
import io.element.android.libraries.matrix.api.timeline.item.event.ProfileDetails
import io.element.android.libraries.matrix.api.timeline.item.virtual.VirtualTimelineItem
import io.element.android.libraries.psstl2b.contacts.PsstNameResolver
import io.element.android.libraries.psstl2b.contacts.PsstNicknameLocalCopy
import io.element.android.libraries.psstl2b.contacts.PsstNicknameMap
import io.element.android.libraries.psstl2b.contacts.PsstNicknameStore
import io.element.android.libraries.psstl2b.contacts.PsstNicknameSync
import io.element.android.libraries.psstl2b.contacts.PsstPrivateStoreTexts
import io.element.android.libraries.psstl2b.history.HistoryClearService
import io.element.android.libraries.psstl2b.history.HistoryClearedMarker
import io.element.android.libraries.psstl2b.history.HistoryCutoffFilter
import io.element.android.libraries.psstl2b.history.HistoryRedactionProgress
import io.element.android.libraries.psstl2b.history.HistoryTimelineEntry
import io.element.android.libraries.psstl2b.schedule.ScheduledMessagesEngine
import io.element.android.libraries.psstl2b.search.MessageSearchStore
import io.element.android.libraries.psstl2b.search.SearchIndexFeeder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstL2bService(
    val client: MatrixClient,
    @ApplicationContext val context: Context,
    private val credentialsProvider: PsstCredentialsProvider,
    private val roomSettingsService: PsstRoomSettingsService,
    private val registry: PsstL2bRegistry,
) : PsstL2bService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stem = EncryptedTextFile.accountStem(client.sessionId.value)
    val credentials = { credentialsProvider.credentials(client) }

    // MARK: - Custom contact names (L2-19)

    private val nicknameFile = EncryptedTextFile(context, "nicknames-$stem.json")
    val nicknameStore = PsstNicknameStore(
        initial = runCatching { PsstNicknameLocalCopy.decode(nicknameFile.read()) }.getOrNull() ?: PsstNicknameLocalCopy(),
        persist = { copy -> scope.launch(Dispatchers.IO) { nicknameFile.write(copy.encoded()) } },
    )
    val nicknameSync = PsstNicknameSync(
        store = nicknameStore,
        texts = PsstPrivateStoreTexts(
            roomName = context.getString(R.string.psst_l2_contacts_store_room_name),
            roomTopic = context.getString(R.string.psst_l2_contacts_store_room_topic),
            noticeBody = context.getString(R.string.psst_l2_contacts_store_notice_body),
        ),
    )
    private val privateStoreBackend = MatrixPrivateStoreBackend(client, credentials, scope) { roomId, json ->
        roomSettingsService.sendRawMessage(roomId, json).isSuccess
    }

    // MARK: - Clear history (L2-18)

    val historyStore = PrefsHistoryLocalStore(context, stem)
    val historyServer = MatrixHistoryServer(credentials)
    val historyService = HistoryClearService(historyServer, client.sessionId.value, historyStore)
    private val blockedBackPagination = ConcurrentHashMap.newKeySet<RoomId>()
    private val refreshedRooms = ConcurrentHashMap.newKeySet<RoomId>()

    /** Progress of a running "for everyone" clear, per room (the dialog may be closed meanwhile). */
    val redactionProgress = MutableStateFlow<Map<String, HistoryRedactionProgress>>(emptyMap())

    // MARK: - Local search (L2-14)

    private val searchStoreLazy = lazy { SqlCipherMessageSearchStore.open(context, client.sessionId.value) }
    val searchStore: MessageSearchStore? get() = searchStoreLazy.value
    val searchFeeder = SearchIndexFeeder { searchStore }

    // MARK: - Scheduled messages (L2-09)

    val scheduleEngine: ScheduledMessagesEngine by lazy { ScheduleEngines.create(context, client, credentialsProvider) }

    init {
        nicknameSync.attach(privateStoreBackend)
        nicknameSync.onLiveSnapshot = { json -> scope.launch { nicknameSync.receive(json) } }
        historyStore.onAdvance = { roomId, marker ->
            scope.launch(Dispatchers.IO) { searchFeeder.removeRoom(roomId, marker.clearedBeforeTimestamp) }
        }
        registry.register(this)
    }

    // MARK: - PsstL2bService

    override val changes: Flow<Unit> = merge(
        nicknameStore.copy.map { it.map to it.roomId }.distinctUntilChanged().drop(1).map { },
        historyStore.cutoffs.drop(1).map { },
    )

    override fun nickname(userId: UserId): String? = nicknameStore.nickname(userId.value)

    override fun personName(userId: UserId, original: String?): String? = nicknameStore.displayName(userId.value, original)

    override fun roomName(roomInfo: RoomInfo): String? {
        val heroes = roomInfo.heroes.map { it.userId.value }
        return PsstNameResolver.roomName(roomInfo.isDm, roomInfo.rawName, heroes, roomInfo.name, nicknameStore.map)
    }

    override fun isHiddenRoom(roomId: RoomId): Boolean = nicknameStore.isPrivateStoreRoom(roomId.value)

    override fun historyCutoff(roomId: RoomId): HistoryClearedMarker? = historyStore.marker(roomId.value)

    override fun roomListPreviewOverride(roomId: RoomId, latestEventTimestamp: Long?): CharSequence? =
        if (HistoryCutoffFilter.hidesPreview(latestEventTimestamp, historyStore.marker(roomId.value))) {
            context.getString(R.string.psst_l2_history_preview_cleared)
        } else {
            null
        }

    override fun isBackPaginationBlocked(roomId: RoomId): Boolean = roomId in blockedBackPagination

    override fun transformTimeline(roomId: RoomId, roomName: () -> String?, items: Flow<List<MatrixTimelineItem>>): Flow<List<MatrixTimelineItem>> =
        combine(
            items,
            historyStore.cutoffs.map { it[roomId.value] }.distinctUntilChanged(),
            nicknameStore.copy.map { it.map }.distinctUntilChanged(),
        ) { raw, marker, names ->
            val visible = filterCutoff(roomId, raw, marker)
            feedSearch(roomId, roomName, visible, names)
            withNicknames(visible, names)
        }.onStart {
            // The room's marker may have been set on another device (iOS, web, another Android).
            if (refreshedRooms.add(roomId)) scope.launch { historyService.refresh(roomId.value) }
        }

    private fun filterCutoff(roomId: RoomId, raw: List<MatrixTimelineItem>, marker: HistoryClearedMarker?): List<MatrixTimelineItem> {
        if (marker == null) {
            blockedBackPagination.remove(roomId)
            return raw
        }
        val entries = raw.map { item ->
            when (item) {
                is MatrixTimelineItem.Event -> HistoryTimelineEntry.Event(item.event.timestamp, item.event.eventId?.value)
                is MatrixTimelineItem.Virtual -> when (item.virtual) {
                    is VirtualTimelineItem.DayDivider -> HistoryTimelineEntry.DayDivider
                    VirtualTimelineItem.ReadMarker -> HistoryTimelineEntry.ReadMarker
                    else -> HistoryTimelineEntry.Other
                }
                MatrixTimelineItem.Other -> HistoryTimelineEntry.Other
            }
        }
        val reaches = HistoryCutoffFilter.reachesCutoff(entries, marker)
        if (reaches) blockedBackPagination.add(roomId) else blockedBackPagination.remove(roomId)
        return HistoryCutoffFilter.visibleIndices(entries, marker).map { raw[it] }.filterNot { item ->
            // The history before the cutoff is not loaded any more: no "loading older messages" spinner.
            reaches && item is MatrixTimelineItem.Virtual &&
                (item.virtual as? VirtualTimelineItem.LoadingIndicator)?.direction == Timeline.PaginationDirection.BACKWARDS
        }
    }

    private fun feedSearch(roomId: RoomId, roomName: () -> String?, items: List<MatrixTimelineItem>, names: PsstNicknameMap) {
        // Rooms with disappearing messages are never indexed: their text must not outlive them here.
        if (roomSettingsService.cachedSettings(roomId).retentionMaxLifetimeMs != null) {
            scope.launch(Dispatchers.IO) { searchFeeder.removeRoom(roomId.value) }
            return
        }
        if (isHiddenRoom(roomId)) return
        val feed = TimelineIndexing.feedItems(roomId.value, roomName().orEmpty(), items) { userId, original ->
            PsstNameResolver.personName(userId, original, names)
        }
        if (feed.isEmpty()) return
        scope.launch(Dispatchers.IO) { runCatching { searchFeeder.feed(feed) }.onFailure { Timber.w(it, "PSST: indexing failed") } }
    }

    private fun withNicknames(items: List<MatrixTimelineItem>, names: PsstNicknameMap): List<MatrixTimelineItem> {
        if (names.names.isEmpty()) return items
        return items.map { item ->
            val event = (item as? MatrixTimelineItem.Event)?.event ?: return@map item
            val nickname = names.nickname(event.sender.value) ?: return@map item
            val profile = event.senderProfile
            val newProfile = if (profile is ProfileDetails.Ready) {
                profile.displayName?.takeIf { it.isNotEmpty() }?.let { nicknameStore.noteOriginal(it, event.sender.value) }
                profile.copy(displayName = nickname, displayNameAmbiguous = false)
            } else {
                ProfileDetails.Ready(displayName = nickname, displayNameAmbiguous = false, avatarUrl = null, displayedStatus = null)
            }
            item.copy(event = event.copy(senderProfile = newProfile))
        }
    }

    // MARK: - Background work

    override suspend fun runWhileVisible() = coroutineScope {
        registry.markCurrent(this@DefaultPsstL2bService)
        launch {
            // Names: retry (keys arriving on a fresh device, offline edits) every minute while visible.
            while (isActive) {
                runCatching { nicknameSync.refresh() }.onFailure { Timber.w(it, "PSST: nickname sync") }
                delay(60_000)
            }
        }
        launch {
            // Cleared history set on other devices (index for rooms not opened yet) + resume interrupted clears.
            runCatching { historyService.refreshIndex() }
            for (job in historyStore.pendingJobs()) {
                runCatching { runRedactionJob(job.roomId) { historyService.run(job, it) } }
            }
        }
        launch {
            while (isActive) {
                runCatching { scheduleEngine.tick() }.onFailure { Timber.w(it, "PSST: scheduled messages") }
                delay(ScheduledMessagesEngine.FOREGROUND_INTERVAL_MS)
            }
        }
        Unit
    }

    /** Runs a "for everyone" clear, publishing its progress (also when the dialog was closed). */
    suspend fun runRedactionJob(roomId: String, block: suspend ((HistoryRedactionProgress) -> Unit) -> HistoryRedactionProgress): HistoryRedactionProgress {
        val result = block { progress -> redactionProgress.value = redactionProgress.value + (roomId to progress) }
        redactionProgress.value = redactionProgress.value + (roomId to result)
        return result
    }

    /** Starts a clear in the session scope (survives the dialog). */
    fun launchInSession(block: suspend () -> Unit) = scope.launch { block() }
}
