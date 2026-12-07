/*
 * PSST (R-2701, F): noticing that an admin turned the walkie-talkie off while this device is connected.
 *
 * The SDK's state listener does not report a remote change of the custom `eu.macet.psst.ptt` state in time (the sliding
 * sync does not carry custom state of a room that is not open), so a connected session also re-reads the parent's state
 * from the homeserver every [PTT_PARENT_STATE_REFRESH_MS]. Found in QA: a member stayed connected after the admin of
 * another device turned it off.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import io.element.android.libraries.psstptt.PsstPttState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

const val PTT_PARENT_STATE_REFRESH_MS = 10_000L

/** Off, or pointing to another PTT room: the session of [pttRoomId] has to end. Unknown (null) keeps it. */
fun isPttTurnedOff(state: PsstPttState?, pttRoomId: String): Boolean = state != null && (!state.isUsable || state.roomID != pttRoomId)

/** Re-reads the parent's state every [intervalMs] while the scope lives; failures are ignored (offline). */
fun CoroutineScope.launchParentStateRefresh(intervalMs: Long = PTT_PARENT_STATE_REFRESH_MS, refresh: suspend () -> Unit): Job = launch {
    while (isActive) {
        delay(intervalMs)
        runCatching { refresh() }.onFailure { Timber.d("PSST: walkie-talkie state not refreshed: ${it.message}") }
    }
}
