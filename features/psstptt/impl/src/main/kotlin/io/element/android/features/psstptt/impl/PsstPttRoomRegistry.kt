/*
 * PSST (R-2701, F): which rooms are PTT rooms (create type eu.macet.psst.ptt), so no list shows them: the room list,
 * search, forward and share targets. Known from the parent states this device read, the rooms it created or joined and
 * the create type checked by PsstPttService.runWhileVisible. A room that looks like one (named „Vysielačka“, restricted,
 * not a DM) stays hidden until the check says it is not. Only room IDs are stored.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.content.Context
import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstptt.api.PsstPttHiddenRooms
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.matrix.api.room.join.JoinRule
import io.element.android.libraries.psstptt.PsstPttRoomRules
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.concurrent.ConcurrentHashMap

interface PsstPttRoomRegistry : PsstPttHiddenRooms {
    fun markPttRoom(roomId: RoomId)
    fun markNotPttRoom(roomId: RoomId)

    /** A room that looks like a PTT room but was not checked yet. */
    fun needsCheck(info: RoomInfo): Boolean

    /** The PTT room last known for a parent (also after the walkie-talkie was turned off). */
    fun lastPttRoom(parentId: RoomId): RoomId?
    fun setLastPttRoom(parentId: RoomId, pttRoomId: RoomId)

    /** PSST (R-2701-UX, A0.4): every parent → PTT room this device knows. */
    fun knownParents(): Map<RoomId, RoomId>

    /** PSST (A-PUSH): [roomId] is a known PTT room. */
    fun isPttRoomId(roomId: String): Boolean = false
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultPsstPttRoomRegistry(
    @ApplicationContext context: Context,
) : PsstPttRoomRegistry {
    private val prefs: SharedPreferences = context.getSharedPreferences("psst_ptt_rooms", Context.MODE_PRIVATE)
    private val ptt: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(prefs.getStringSet(KEY_PTT, emptySet()).orEmpty()) }
    private val notPtt: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(prefs.getStringSet(KEY_NOT, emptySet()).orEmpty()) }
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override val changes: Flow<Unit> = _changes

    override fun isHidden(info: RoomInfo): Boolean {
        val id = info.id.value
        if (id in ptt) return true
        if (id in notPtt) return false
        return looksLikePttRoom(info)
    }

    override fun needsCheck(info: RoomInfo): Boolean = info.id.value !in ptt && info.id.value !in notPtt && looksLikePttRoom(info)

    private fun looksLikePttRoom(info: RoomInfo) = PsstPttRoomRules.looksLikePttRoom(
        rawName = info.rawName,
        isDm = info.isDm,
        isSpace = info.isSpace,
        isRestricted = info.joinRule is JoinRule.Restricted,
    )

    override fun markPttRoom(roomId: RoomId) {
        notPtt.remove(roomId.value)
        if (ptt.add(roomId.value)) save()
    }

    override fun markNotPttRoom(roomId: RoomId) {
        if (roomId.value in ptt) return
        if (notPtt.add(roomId.value)) save()
    }

    private fun save() {
        prefs.edit().putStringSet(KEY_PTT, ptt.toSet()).putStringSet(KEY_NOT, notPtt.toSet()).apply()
        _changes.tryEmit(Unit)
    }

    override fun lastPttRoom(parentId: RoomId): RoomId? = prefs.getString("p|${parentId.value}", null)?.let(::RoomId)

    override fun setLastPttRoom(parentId: RoomId, pttRoomId: RoomId) {
        prefs.edit().putString("p|${parentId.value}", pttRoomId.value).apply()
        markPttRoom(pttRoomId)
    }

    override fun isPttRoomId(roomId: String): Boolean = roomId in ptt

    override fun knownParents(): Map<RoomId, RoomId> = prefs.all
        .filterKeys { it.startsWith("p|") }
        .mapNotNull { (key, value) -> (value as? String)?.let { RoomId(key.removePrefix("p|")) to RoomId(it) } }
        .toMap()

    private companion object {
        const val KEY_PTT = "ptt"
        const val KEY_NOT = "not"
    }
}

/** The lists' view of the registry. */
@ContributesBinding(AppScope::class)
class DefaultPsstPttHiddenRooms(
    registry: PsstPttRoomRegistry,
) : PsstPttHiddenRooms by registry
