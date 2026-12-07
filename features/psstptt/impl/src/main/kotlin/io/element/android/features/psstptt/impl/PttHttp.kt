/*
 * PSST (R-2701, F): the two plain HTTP calls of the walkie-talkie, with the session's token, to the session's own
 * homeserver only (https://chat.psst.pro for psst accounts; the token never goes anywhere else):
 *   PUT  /_matrix/client/v3/pushrules/global/room/<ptt>  {"actions":[]}   floor events never notify
 *   POST /_psst/ptt/wake                                 {"room_id":…}    after a take, fire and forget
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.PsstCredentialsProvider
import io.element.android.libraries.psstptt.PsstPttSpecs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class PttHttp(
    private val matrixClient: MatrixClient,
    private val credentialsProvider: PsstCredentialsProvider,
) {
    suspend fun setSilentPushRule(pttRoomId: RoomId): Result<Unit> =
        request("PUT", PsstPttSpecs.pushRulePath(pttRoomId.value), PsstPttSpecs.PUSH_RULE_JSON)

    suspend fun wake(pttRoomId: RoomId): Result<Unit> = request("POST", PsstPttSpecs.WAKE_PATH, PsstPttSpecs.wakeBody(pttRoomId.value))

    private suspend fun request(method: String, path: String, body: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = credentialsProvider.credentials(matrixClient) ?: error("No session")
            val connection = URL(credentials.homeserverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Authorization", "Bearer ${credentials.accessToken}")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                check(code in 200..299) { "HTTP $code" }
            } finally {
                connection.disconnect()
            }
        }
    }
}
