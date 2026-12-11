/*
 * PSST (A-PUSH): the walkie-talkie this device is connected to, kept on disk while connected and cleared when the
 * session ends (disconnect, failure, turned off). When the process is killed while connected it stays, so a
 * walkie-talkie wake push knows the walkie-talkie should be running.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.annotations.ApplicationContext

data class PsstPttConnection(
    val sessionId: String,
    val parentRoomId: String,
    val pttRoomId: String?,
    val roomName: String,
)

@SingleIn(AppScope::class)
@Inject
class PsstPttLastConnection(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("psst_ptt_last_connection", Context.MODE_PRIVATE)

    fun get(): PsstPttConnection? {
        val sessionId = prefs.getString(KEY_SESSION, null) ?: return null
        val parent = prefs.getString(KEY_PARENT, null) ?: return null
        return PsstPttConnection(sessionId, parent, prefs.getString(KEY_PTT, null), prefs.getString(KEY_NAME, null).orEmpty())
    }

    fun set(connection: PsstPttConnection) {
        prefs.edit {
            putString(KEY_SESSION, connection.sessionId)
            putString(KEY_PARENT, connection.parentRoomId)
            putString(KEY_PTT, connection.pttRoomId)
            putString(KEY_NAME, connection.roomName)
        }
    }

    fun clear(parentRoomId: String) {
        if (prefs.getString(KEY_PARENT, null) == parentRoomId) prefs.edit { clear() }
    }

    private companion object {
        const val KEY_SESSION = "session"
        const val KEY_PARENT = "parent"
        const val KEY_PTT = "ptt"
        const val KEY_NAME = "name"
    }
}
