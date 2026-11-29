/*
 * PSST (R-2612, L2-13): the psst GIF proxy client — search and bytes only through https://app.psst.pro/gif/ with the
 * Matrix access token (nginx checks it with whoami, 5 requests/s per token). Never contacts Wikimedia directly.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.gif

import android.util.LruCache
import io.element.android.features.psstl2b.impl.http.PsstHttp
import io.element.android.libraries.psstl2b.gif.CommonsGifApi
import io.element.android.libraries.psstl2b.gif.GifItem
import java.io.IOException

class GifProxyClient(private val accessToken: () -> String?) {
    private val cache = object : LruCache<String, ByteArray>(30 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    class GifException(message: String) : IOException(message)

    suspend fun search(query: String, offset: Int = 0): List<GifItem> {
        val token = accessToken() ?: throw GifException("no session")
        val url = CommonsGifApi.searchUrl(query, offset) ?: return emptyList()
        val response = PsstHttp.request(url, token)
        if (response.status != 200) throw GifException("HTTP ${response.status}")
        return CommonsGifApi.parseSearch(response.body) ?: throw GifException("invalid answer")
    }

    /** The bytes of a GIF or thumbnail — only for URLs on the proxy. */
    suspend fun data(url: String): ByteArray {
        cache.get(url)?.let { return it }
        if (!CommonsGifApi.isProxyMediaUrl(url)) throw GifException("not a proxy URL")
        val token = accessToken() ?: throw GifException("no session")
        val response = PsstHttp.request(url, token, binary = true)
        val bytes = response.bytes
        if (response.status != 200 || bytes == null) throw GifException("HTTP ${response.status}")
        cache.put(url, bytes)
        return bytes
    }
}
