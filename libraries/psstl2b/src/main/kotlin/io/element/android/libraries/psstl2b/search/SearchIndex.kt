/*
 * PSST (R-2612, L2-14): the on-device index of decrypted messages. The app's implementation is a SQLCipher database
 * (encrypted at rest with a key kept in the Android Keystore, never backed up, never sent anywhere); the in-memory one
 * here has exactly the same matching rules and is the reference for the tests.
 *
 * Fed from the decrypted timeline items the app builds; edits replace (same event ID), redactions remove, rooms with
 * disappearing messages are never indexed (and dropped when they are switched on), "clear history" removes the rows up
 * to the cutoff.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.search

interface MessageSearchStore {
    fun upsert(messages: List<IndexedMessage>)
    fun remove(eventIds: List<String>)
    fun removeRoom(roomId: String)

    /** "Clear history": removes a room's messages up to and including [timestampMs] (origin_server_ts). */
    fun removeRoom(roomId: String, upToMs: Long)
    fun wipe()
    fun search(query: String, filter: SearchFilter, limit: Int = 50, offset: Int = 0): List<SearchHit>
    fun rooms(): List<Pair<String, String>>
    fun senders(roomId: String?): List<Pair<String, String>>
    fun count(): Int
    fun contains(eventId: String): Boolean
}

class InMemoryMessageSearchStore : MessageSearchStore {
    private val rows = LinkedHashMap<String, IndexedMessage>()

    @Synchronized override fun upsert(messages: List<IndexedMessage>) {
        for (m in messages) rows[m.eventId] = m
    }

    @Synchronized override fun remove(eventIds: List<String>) {
        eventIds.forEach(rows::remove)
    }

    @Synchronized override fun removeRoom(roomId: String) {
        rows.values.removeAll { it.roomId == roomId }
    }

    @Synchronized override fun removeRoom(roomId: String, upToMs: Long) {
        rows.values.removeAll { it.roomId == roomId && it.timestampMs <= upToMs }
    }

    @Synchronized override fun wipe() = rows.clear()

    @Synchronized override fun search(query: String, filter: SearchFilter, limit: Int, offset: Int): List<SearchHit> {
        val words = TextNormalizer.tokens(query)
        if (words.isEmpty() && filter.isEmpty) return emptyList()
        return rows.values.asSequence()
            .filter { words.isEmpty() || TextNormalizer.matchesIndex(TextNormalizer.indexColumn(it.body), query) }
            .filter { filter.roomId == null || it.roomId == filter.roomId }
            .filter { filter.senderId == null || it.senderId == filter.senderId }
            .filter { filter.category.kinds?.contains(it.kind) ?: true }
            .filter { filter.category != SearchCategory.LINKS || it.hasLink }
            .sortedByDescending { it.timestampMs }
            .drop(offset)
            .take(limit)
            .map { SearchHit(it, TextNormalizer.snippet(it.body, query)) }
            .toList()
    }

    @Synchronized override fun rooms(): List<Pair<String, String>> =
        rows.values.groupBy { it.roomId }.entries.sortedByDescending { e -> e.value.maxOf { it.timestampMs } }
            .map { it.key to it.value.maxBy { m -> m.timestampMs }.roomName }

    @Synchronized override fun senders(roomId: String?): List<Pair<String, String>> =
        rows.values.filter { roomId == null || it.roomId == roomId }.groupBy { it.senderId }
            .map { it.key to it.value.first().senderName }
            .sortedBy { it.second.lowercase() }

    @Synchronized override fun count() = rows.size

    @Synchronized override fun contains(eventId: String) = eventId in rows
}

/** Feeds an index from timeline items, skipping what was already written (timeline updates repeat the same items). */
class SearchIndexFeeder(private val store: () -> MessageSearchStore?) {
    sealed interface Item {
        data class Message(val message: IndexedMessage) : Item
        data class Removed(val eventId: String) : Item
    }

    private val written = HashMap<String, Int>()

    @Synchronized
    fun feed(items: List<Item>) {
        val index = store() ?: return
        val upserts = mutableListOf<IndexedMessage>()
        val removals = mutableListOf<String>()
        for (item in items) {
            when (item) {
                is Item.Message -> {
                    val m = item.message
                    val fingerprint = listOf(m.body, m.kind, m.roomName, m.senderName).hashCode().let { if (it == 0) 1 else it }
                    if (written[m.eventId] == fingerprint) continue
                    written[m.eventId] = fingerprint
                    upserts += m
                }
                is Item.Removed -> {
                    if (written[item.eventId] == 0) continue
                    written[item.eventId] = 0
                    removals += item.eventId
                }
            }
        }
        if (written.size > 50_000) written.clear()
        index.upsert(upserts)
        index.remove(removals)
    }

    @Synchronized
    fun removeRoom(roomId: String, upToMs: Long? = null) {
        val index = store() ?: return
        if (upToMs == null) index.removeRoom(roomId) else index.removeRoom(roomId, upToMs)
        written.clear()
    }

    @Synchronized
    fun wipe() {
        store()?.wipe()
        written.clear()
    }
}
