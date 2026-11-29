/*
 * PSST (R-2612, L2-19): keeps the custom names in sync with the private encrypted room — port of iOS
 * PsstContacts/Store/PsstNicknameStore.swift + Sync/PsstNicknameSync.swift.
 *
 * - The local copy is used at once (also offline and on a fresh device whose keys have not arrived yet).
 * - A snapshot from the room is merged entry by entry; when this device knows something the snapshot lacks, it
 *   publishes the merged map. Publishing never deletes anything (absent ≠ restored), so a partial map is always safe.
 * - A room whose messages can't be decrypted yet is retried later; nothing is overwritten meanwhile.
 * - The room is created only on the first edit, after re-reading the account data from the server. If two devices
 *   create one at the same time, both keep the oldest (PsstPrivateStoreRecord.winner).
 * - Nothing is ever sent to a room that is not end-to-end encrypted or has another member (backend.state).
 * - The private room is recognised by its ID from the account data (never by its name), so psst lab and psst share it.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.contacts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PsstPointerFetch {
    data class Content(val json: String) : PsstPointerFetch
    data object NotSet : PsstPointerFetch
    data object Failed : PsstPointerFetch
}

enum class PsstPrivateRoomState {
    /** Joined, encrypted, only me: safe to read and write. */
    USABLE,

    /** Not known yet (not synced to this device, encryption state unknown): wait, don't replace it. */
    UNKNOWN,

    /** Left, banned, unencrypted or has other members: never write there; a new room may be created. */
    UNUSABLE,
}

sealed interface PsstSnapshotLoad {
    /** Decrypted snapshot contents (event or content JSON) sent by the user. */
    data class Loaded(val contents: List<String>) : PsstSnapshotLoad

    /** Only undecryptable messages were found (keys not here yet). */
    data object Undecryptable : PsstSnapshotLoad

    /** The room's timeline could not be read. */
    data object Failed : PsstSnapshotLoad
}

/** What the sync needs from Matrix (the app's glue, a fake in tests). */
interface PsstPrivateStoreBackend {
    val ownUserId: String

    /** Server copy of the account data (GET …/account_data/eu.macet.psst.private_store). */
    suspend fun fetchPointer(): PsstPointerFetch

    /** The synced local copy of the account data (null = none). */
    suspend fun localPointer(): String?
    suspend fun writePointer(contentJson: String): Boolean

    /** Creates a private room, E2EE from creation, no other members; returns its ID. */
    suspend fun createPrivateRoom(name: String, topic: String): String?
    suspend fun state(roomId: String): PsstPrivateRoomState
    suspend fun loadSnapshots(roomId: String): PsstSnapshotLoad
    suspend fun send(roomId: String, contentJson: String): Boolean

    /** Starts delivering new snapshots (content or event JSON) to [onSnapshot]; call close() on the result to stop. */
    fun observe(roomId: String, onSnapshot: (String) -> Unit): AutoCloseable?
}

enum class PsstNicknameSyncStatus { IDLE, SYNCING, SYNCED, PENDING, WAITING_FOR_KEYS, FAILED }

/** The texts the sync writes (localised by the app; "psst", never "psst lab"). */
data class PsstPrivateStoreTexts(val roomName: String, val roomTopic: String, val noticeBody: String)

/** The custom names in effect on this device (thread-safe; persisted through [persist]). */
class PsstNicknameStore(
    initial: PsstNicknameLocalCopy = PsstNicknameLocalCopy(),
    private val persist: (PsstNicknameLocalCopy) -> Unit = {},
) {
    private val state = MutableStateFlow(initial)
    val copy: StateFlow<PsstNicknameLocalCopy> = state.asStateFlow()

    /** Original (non-custom) names seen by the app's hooks, for the profile screen. */
    private val originals = java.util.concurrent.ConcurrentHashMap<String, String>()

    val map: PsstNicknameMap get() = state.value.map
    val localCopy: PsstNicknameLocalCopy get() = state.value

    fun nickname(userId: String): String? = map.nickname(userId)

    /** Hook for every place that shows a person's name: the custom name if set, else [original]. */
    fun displayName(userId: String, original: String?): String? {
        val nickname = nickname(userId) ?: return original
        if (!original.isNullOrEmpty()) originals[userId] = original
        return nickname
    }

    fun noteOriginal(name: String, userId: String) {
        originals[userId] = name
    }

    fun originalName(userId: String): String? = originals[userId]

    fun isPrivateStoreRoom(roomId: String): Boolean = state.value.roomId == roomId

    @Synchronized
    fun setLocal(name: String?, userId: String, now: Long): PsstNicknameMap {
        val next = state.value.copy(map = state.value.map.set(name, userId, now), needsPublish = true)
        update(next)
        return next.map
    }

    @Synchronized
    fun merge(remote: PsstNicknameMap): PsstNicknameMap {
        val before = state.value
        val merged = before.map.merged(remote)
        if (merged != before.map) update(before.copy(map = merged))
        return merged
    }

    @Synchronized
    fun setNeedsPublish(value: Boolean) {
        if (state.value.needsPublish != value) update(state.value.copy(needsPublish = value))
    }

    @Synchronized
    fun setRoomId(roomId: String?) {
        if (state.value.roomId != roomId) update(state.value.copy(roomId = roomId))
    }

    @Synchronized
    fun replace(copy: PsstNicknameLocalCopy) {
        originals.clear()
        state.value = copy
    }

    private fun update(next: PsstNicknameLocalCopy) {
        state.value = next
        persist(next)
    }
}

class PsstNicknameSync(
    val store: PsstNicknameStore,
    private val texts: PsstPrivateStoreTexts,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val statusFlow = MutableStateFlow(PsstNicknameSyncStatus.IDLE)
    val status: StateFlow<PsstNicknameSyncStatus> = statusFlow.asStateFlow()

    private var backend: PsstPrivateStoreBackend? = null
    private var record: PsstPrivateStoreRecord? = null
    private var observation: AutoCloseable? = null
    private var observedRoomId: String? = null
    private val mutex = Mutex()

    /** Everything the room is known to contain: the yardstick for "do I know something the room doesn't". */
    private var remoteKnown = PsstNicknameMap.EMPTY

    val roomId: String? get() = record?.roomId

    /** Attaches a backend (a new session); call [refresh] afterwards. */
    fun attach(backend: PsstPrivateStoreBackend) {
        detach()
        this.backend = backend
        remoteKnown = PsstNicknameMap.EMPTY
        statusFlow.value = if (store.localCopy.needsPublish) PsstNicknameSyncStatus.PENDING else PsstNicknameSyncStatus.IDLE
    }

    fun detach() {
        observation?.close()
        observation = null
        observedRoomId = null
        record = null
        backend = null
    }

    /** Re-reads the room (foreground, timer, after keys arrived) and publishes pending local edits. */
    suspend fun refresh() = mutex.withLock { performRefresh() }

    /** Sets (name) or restores (null / blank) a custom name. */
    suspend fun setNickname(name: String?, userId: String) {
        store.setLocal(name, userId, clock())
        statusFlow.value = PsstNicknameSyncStatus.PENDING
        mutex.withLock { performPublish(create = true) }
    }

    /** Live snapshot from the room (another device edited). Returns true when a publish should follow. */
    suspend fun receive(json: String) {
        val backend = backend ?: return
        val remote = PsstNicknameCodec.decode(json, backend.ownUserId) ?: return
        val needsPublish = mutex.withLock {
            store.merge(remote)
            remoteKnown = remoteKnown.merged(remote)
            if (status.value in setOf(PsstNicknameSyncStatus.WAITING_FOR_KEYS, PsstNicknameSyncStatus.IDLE, PsstNicknameSyncStatus.FAILED)) {
                statusFlow.value = PsstNicknameSyncStatus.SYNCED
            }
            store.map.hasNews(remoteKnown)
        }
        if (needsPublish) mutex.withLock { performPublish(create = false) }
    }

    private suspend fun performRefresh() {
        if (backend == null) return
        if (status.value != PsstNicknameSyncStatus.PENDING) statusFlow.value = PsstNicknameSyncStatus.SYNCING
        val roomId = resolveRoom(create = false)
        if (roomId == null) {
            statusFlow.value = when {
                store.localCopy.needsPublish -> PsstNicknameSyncStatus.PENDING
                status.value == PsstNicknameSyncStatus.SYNCING -> PsstNicknameSyncStatus.IDLE
                else -> status.value
            }
            return
        }
        val remote = load(roomId)
        if (store.localCopy.needsPublish || (remote != null && store.map.hasNews(remoteKnown))) {
            performPublish(create = false)
        }
    }

    private suspend fun load(roomId: String): PsstNicknameMap? {
        val backend = backend ?: return null
        return when (val result = backend.loadSnapshots(roomId)) {
            is PsstSnapshotLoad.Loaded -> {
                val remote = result.contents.mapNotNull { PsstNicknameCodec.decode(it, backend.ownUserId) }
                    .fold(PsstNicknameMap.EMPTY) { acc, map -> acc.merged(map) }
                store.merge(remote)
                remoteKnown = remoteKnown.merged(remote)
                statusFlow.value = if (store.localCopy.needsPublish) PsstNicknameSyncStatus.PENDING else PsstNicknameSyncStatus.SYNCED
                remote
            }
            PsstSnapshotLoad.Undecryptable -> {
                statusFlow.value = PsstNicknameSyncStatus.WAITING_FOR_KEYS
                null
            }
            PsstSnapshotLoad.Failed -> {
                statusFlow.value = if (store.localCopy.needsPublish) PsstNicknameSyncStatus.PENDING else PsstNicknameSyncStatus.FAILED
                null
            }
        }
    }

    private suspend fun performPublish(create: Boolean) {
        val backend = backend ?: return
        val roomId = resolveRoom(create)
        if (roomId == null) {
            statusFlow.value = PsstNicknameSyncStatus.PENDING
            return
        }
        // A fresh device that can't read the room yet still publishes its own edits: merging is additive.
        val map = store.map
        if (backend.send(roomId, PsstNicknameCodec.messageContentJson(map, texts.noticeBody))) {
            remoteKnown = remoteKnown.merged(map)
            store.setNeedsPublish(false)
            if (status.value != PsstNicknameSyncStatus.WAITING_FOR_KEYS) statusFlow.value = PsstNicknameSyncStatus.SYNCED
        } else {
            statusFlow.value = PsstNicknameSyncStatus.PENDING
        }
    }

    private suspend fun resolveRoom(create: Boolean): String? {
        val backend = backend ?: return null
        record?.let { known ->
            if (backend.state(known.roomId) == PsstPrivateRoomState.USABLE) {
                startObserving(known.roomId)
                return known.roomId
            }
        }
        var serverRecord: PsstPrivateStoreRecord?
        var serverKnown = true
        when (val fetch = backend.fetchPointer()) {
            is PsstPointerFetch.Content -> serverRecord = PsstPrivateStoreRecord.decode(fetch.json)
            PsstPointerFetch.NotSet -> serverRecord = null
            PsstPointerFetch.Failed -> {
                serverKnown = false
                serverRecord = PsstPrivateStoreRecord.decode(backend.localPointer())
            }
        }
        if (serverRecord != null) {
            when (backend.state(serverRecord.roomId)) {
                PsstPrivateRoomState.USABLE -> {
                    adopt(serverRecord)
                    return serverRecord.roomId
                }
                PsstPrivateRoomState.UNKNOWN -> {
                    // Not synced here yet (fresh device) — never replace a room we can't see yet.
                    store.setRoomId(serverRecord.roomId)
                    return null
                }
                PsstPrivateRoomState.UNUSABLE -> Unit
            }
        }
        // Without a reliable server answer a new room could duplicate one that exists: wait.
        if (!create || !serverKnown) return null
        val created = backend.createPrivateRoom(texts.roomName, texts.roomTopic)?.let { PsstPrivateStoreRecord(it, clock()) } ?: return null

        // Race check: another device may have written its room in the meantime — the oldest wins everywhere.
        var winner = created
        val again = backend.fetchPointer()
        if (again is PsstPointerFetch.Content) {
            val other = PsstPrivateStoreRecord.decode(again.json)
            if (other != null && other.roomId != created.roomId && backend.state(other.roomId) != PsstPrivateRoomState.UNUSABLE) {
                winner = PsstPrivateStoreRecord.winner(other, created)
            }
        }
        if (winner == created) backend.writePointer(created.encoded())
        if (backend.state(winner.roomId) == PsstPrivateRoomState.USABLE) {
            adopt(winner)
            return winner.roomId
        }
        store.setRoomId(winner.roomId)
        return null
    }

    private fun adopt(record: PsstPrivateStoreRecord) {
        if (this.record?.roomId != record.roomId) remoteKnown = PsstNicknameMap.EMPTY
        this.record = record
        store.setRoomId(record.roomId)
        startObserving(record.roomId)
    }

    /** Snapshots observed live are handed to [onLiveSnapshot] (the app re-enters [receive] on its own scope). */
    var onLiveSnapshot: ((String) -> Unit)? = null

    private fun startObserving(roomId: String) {
        val backend = backend ?: return
        if (observedRoomId == roomId) return
        observation?.close()
        observedRoomId = roomId
        observation = backend.observe(roomId) { json -> onLiveSnapshot?.invoke(json) }
    }
}
