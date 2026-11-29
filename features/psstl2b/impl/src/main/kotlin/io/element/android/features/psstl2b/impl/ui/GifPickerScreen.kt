/*
 * PSST (R-2612, L2-13): GIF picker — search Wikimedia Commons through the psst server, animated preview grid, license and
 * author of the chosen GIF, send as an encrypted m.image (image/gif) whose body is the file name.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.DefaultPsstL2bService
import io.element.android.features.psstl2b.impl.gif.GifProxyClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.media.ImageInfo
import io.element.android.libraries.psstl2b.gif.GifItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface GifState {
    data object Idle : GifState
    data object Loading : GifState
    data class Results(val items: List<GifItem>) : GifState
    data object Failed : GifState
}

@Composable
internal fun GifPickerScreen(service: DefaultPsstL2bService, roomId: RoomId, onClose: () -> Unit) {
    val context = LocalContext.current
    val client = remember { GifProxyClient { service.credentials()?.accessToken } }
    val imageLoader = remember {
        ImageLoader.Builder(context).components {
            if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
        }.build()
    }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<GifState>(GifState.Idle) }
    var selected by remember { mutableStateOf<GifItem?>(null) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searchToken by remember { mutableStateOf(0) }

    LaunchedEffect(query, searchToken) {
        if (query.isBlank()) {
            state = GifState.Idle
            return@LaunchedEffect
        }
        delay(450) // debounce: the proxy allows 5 requests/s per token
        state = GifState.Loading
        state = runCatching { GifState.Results(client.search(query)) }.getOrElse { GifState.Failed }
    }

    fun send(item: GifItem) {
        sending = true
        error = null
        scope.launch {
            val ok = runCatching {
                val bytes = client.data(item.mediaUrl)
                val file = withContext(Dispatchers.IO) {
                    File(File(context.cacheDir, "psst-gif").apply { mkdirs() }, item.fileName).apply { writeBytes(bytes) }
                }
                val room = service.client.getJoinedRoom(roomId) ?: error("room")
                try {
                    room.liveTimeline.sendImage(
                        file = file,
                        thumbnailFile = null,
                        imageInfo = ImageInfo(
                            height = item.height.toLong().takeIf { it > 0 },
                            width = item.width.toLong().takeIf { it > 0 },
                            mimetype = "image/gif",
                            size = bytes.size.toLong(),
                            thumbnailInfo = null,
                            thumbnailSource = null,
                            blurhash = null,
                        ),
                        caption = null,
                        formattedCaption = null,
                        inReplyToEventId = null,
                    ).getOrThrow().await().getOrThrow()
                } finally {
                    room.destroy()
                }
            }.isSuccess
            sending = false
            if (ok) onClose() else error = context.getString(R.string.psst_l2_gif_send_failed)
        }
    }

    PsstScreenScaffold(title = stringResource(R.string.psst_l2_gif_title), onClose = onClose) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.psst_l2_gif_search_placeholder)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { searchToken++ }),
        )
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            when (val s = state) {
                GifState.Idle -> CenterText(stringResource(R.string.psst_l2_gif_idle))
                GifState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                GifState.Failed -> CenterText(stringResource(R.string.psst_l2_gif_failed))
                is GifState.Results -> if (s.items.isEmpty()) {
                    CenterText(stringResource(R.string.psst_l2_gif_no_results))
                } else {
                    LazyVerticalGrid(columns = GridCells.Adaptive(110.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(s.items, key = { it.id }) { item ->
                            GifThumbnail(client, imageLoader, item.thumbnailUrl, Modifier.aspectRatio(1f).clickable { selected = item })
                        }
                    }
                }
            }
        }
        selected?.let { item ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GifThumbnail(client, imageLoader, item.thumbnailUrl, Modifier.height(96.dp).aspectRatio(1f))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(item.fileName, style = MaterialTheme.typography.titleSmall)
                        Text(item.attribution(stringResource(R.string.psst_l2_gif_provider)), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { selected = null }) { Text(stringResource(R.string.psst_l2_cancel)) }
                    Button(onClick = { send(item) }, enabled = !sending) {
                        if (sending) CircularProgressIndicator(Modifier.height(18.dp)) else Text(stringResource(R.string.psst_l2_send))
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        Text(
            stringResource(R.string.psst_l2_gif_footer),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun GifThumbnail(client: GifProxyClient, imageLoader: ImageLoader, url: String, modifier: Modifier) {
    val bytes by produceState<ByteArray?>(null, url) { value = runCatching { client.data(url) }.getOrNull() }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        bytes?.let {
            AsyncImage(model = it, imageLoader = imageLoader, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
    }
}

@Composable
internal fun CenterText(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
