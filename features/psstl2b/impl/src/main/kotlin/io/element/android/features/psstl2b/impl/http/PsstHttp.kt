/*
 * PSST (R-2612): the few direct client-server API calls (as the iOS packages make them) — with the session's access token,
 * only to the session's own homeserver and to the psst GIF proxy.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.http

import io.element.android.libraries.matrix.api.room.psst.PsstCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class PsstHttpResponse(val status: Int, val body: String?, val bytes: ByteArray? = null)

object PsstHttp {
    private const val TIMEOUT_MS = 30_000

    /** [path] is appended to the homeserver URL (which may carry a path prefix, with or without a trailing slash). */
    fun homeserverUrl(credentials: PsstCredentials, path: String, query: String? = null): String =
        credentials.homeserverUrl.trimEnd('/') + path + (query?.let { "?$it" } ?: "")

    /** Throws IOException when the network is not reachable. */
    suspend fun request(
        url: String,
        accessToken: String,
        method: String = "GET",
        jsonBody: String? = null,
        binary: Boolean = false,
    ): PsstHttpResponse = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = method
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            if (jsonBody != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            if (binary && status in 200..299) {
                PsstHttpResponse(status, null, stream?.use { it.readBytes() })
            } else {
                PsstHttpResponse(status, stream?.use { it.readBytes().toString(Charsets.UTF_8) })
            }
        } catch (e: IOException) {
            throw e
        } finally {
            connection.disconnect()
        }
    }
}
