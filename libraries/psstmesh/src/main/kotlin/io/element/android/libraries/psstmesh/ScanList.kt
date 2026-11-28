/*
 * PSST (D99, iOS L1c): list of radios found by the BLE scanner. The scanner reports every advertisement (dozens per
 * second per radio, with jittering RSSI). Rows keep their first-seen position (never re-sorted by RSSI — rows must not
 * move under the user's finger) and the list is published at most once per [intervalMs]; the latest state is always
 * delivered (the caller schedules [flush] after [nextFlushDelay]).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

data class DiscoveredRadio(
    /** Bluetooth address */
    val id: String,
    val name: String,
    val rssi: Int,
    /** epoch ms */
    val lastSeen: Long,
)

class ScanList(private val intervalMs: Long = 500) {
    private val discovered = HashMap<String, DiscoveredRadio>()
    private val order = ArrayList<String>()
    private var pending: List<DiscoveredRadio>? = null
    private var lastPublish = Long.MIN_VALUE / 2

    /** What the UI shows. */
    var published: List<DiscoveredRadio> = emptyList()
        private set

    /** One advertisement. Returns true when [published] changed. */
    fun ingest(id: String, name: String, rssi: Int, now: Long): Boolean {
        if (!discovered.containsKey(id)) order += id
        discovered[id] = DiscoveredRadio(id, name, rssi, now)
        pending = order.mapNotNull { discovered[it] }
        return flush(now)
    }

    /** Publishes pending results if the last update is at least [intervalMs] old. Returns true when [published] changed. */
    fun flush(now: Long): Boolean {
        val r = pending ?: return false
        if (now - lastPublish < intervalMs) return false
        pending = null
        lastPublish = now
        if (r == published) return false
        published = r
        return true
    }

    /** ms until a pending update may be published, or null when nothing is pending. */
    fun nextFlushDelay(now: Long): Long? = pending?.let { maxOf(0, intervalMs - (now - lastPublish)) }

    fun clear() {
        discovered.clear()
        order.clear()
        pending = null
        published = emptyList()
    }
}
