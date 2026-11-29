/*
 * PSST (R-2612, L2-14): search the local index of decrypted messages — diacritics-insensitive word prefixes, filters
 * chat / sender / photos / files / links, newest first; a result opens the message in its chat (psst.pro permalink).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.ui

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.DefaultPsstL2bService
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import io.element.android.libraries.psstl2b.search.SearchCategory
import io.element.android.libraries.psstl2b.search.SearchFilter
import io.element.android.libraries.psstl2b.search.SearchHit
import io.element.android.libraries.psstl2b.search.Snippet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Date

@Composable
internal fun LocalSearchScreen(service: DefaultPsstL2bService, fixedRoomId: RoomId?, onClose: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter(roomId = fixedRoomId?.value)) }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var rooms by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var senders by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var count by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(query, filter, refresh) {
        delay(200)
        withContext(Dispatchers.IO) {
            val store = service.searchStore
            hits = store?.search(query, filter, 100, 0).orEmpty()
                // Belt and braces: nothing before a room's history cutoff.
                .filterNot { hit -> service.historyStore.marker(hit.message.roomId)?.hides(hit.message.timestampMs, hit.message.eventId) == true }
            rooms = store?.rooms().orEmpty()
            senders = store?.senders(filter.roomId).orEmpty()
            count = store?.count() ?: 0
        }
        // A sender who never wrote in the chosen chat: drop the sender filter.
        if (filter.senderId != null && senders.none { it.first == filter.senderId }) filter = filter.copy(senderId = null)
    }

    PsstScreenScaffold(title = stringResource(R.string.psst_l2_search_title), onClose = onClose) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.psst_l2_search_placeholder)) },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (fixedRoomId == null) {
                FilterMenu(
                    label = rooms.firstOrNull { it.first == filter.roomId }?.second ?: stringResource(R.string.psst_l2_search_all_chats),
                    allLabel = stringResource(R.string.psst_l2_search_all_chats),
                    options = rooms,
                ) { filter = filter.copy(roomId = it) }
            }
            FilterMenu(
                label = senders.firstOrNull { it.first == filter.senderId }?.second ?: stringResource(R.string.psst_l2_search_all_senders),
                allLabel = stringResource(R.string.psst_l2_search_all_senders),
                options = senders,
            ) { filter = filter.copy(senderId = it) }
            SearchCategory.entries.forEach { category ->
                FilterChip(
                    selected = filter.category == category,
                    onClick = { filter = filter.copy(category = category) },
                    label = {
                        Text(
                            stringResource(
                                when (category) {
                                    SearchCategory.ALL -> R.string.psst_l2_search_type_all
                                    SearchCategory.PHOTOS -> R.string.psst_l2_search_type_photos
                                    SearchCategory.FILES -> R.string.psst_l2_search_type_files
                                    SearchCategory.LINKS -> R.string.psst_l2_search_type_links
                                }
                            )
                        )
                    },
                )
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                query.isBlank() && filter.copy(roomId = null).isEmpty -> CenterText(stringResource(R.string.psst_l2_search_hint))
                hits.isEmpty() -> CenterText(stringResource(R.string.psst_l2_search_no_results))
                else -> LazyColumn {
                    items(hits, key = { it.message.eventId }) { hit ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                val link = PsstPermalinks.event(hit.message.roomId, hit.message.eventId, listOf(service.client.userIdServerName()))
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(context.packageName))
                                    onClose()
                                }
                            }.padding(vertical = 8.dp)
                        ) {
                            val time = DateFormat.getMediumDateFormat(context).format(Date(hit.message.timestampMs))
                            Text("${hit.message.roomName} · ${hit.message.senderName} · $time", style = MaterialTheme.typography.labelMedium)
                            Text(highlighted(hit.snippet), style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
        Text(stringResource(R.string.psst_l2_search_footer, count), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        TextButton(onClick = {
            service.launchInSession { withContext(Dispatchers.IO) { service.searchFeeder.wipe() } }
            refresh++
        }) { Text(stringResource(R.string.psst_l2_search_wipe)) }
    }
}

@Composable
private fun FilterMenu(label: String, allLabel: String, options: List<Pair<String, String>>, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AssistChip(onClick = { expanded = true }, label = { Text(label, maxLines = 1) })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(allLabel) }, onClick = { expanded = false; onSelect(null) })
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name.ifEmpty { id }) }, onClick = { expanded = false; onSelect(id) })
            }
        }
    }
}

private fun highlighted(snippet: Snippet): AnnotatedString = buildAnnotatedString {
    append(snippet.text)
    for (range in snippet.highlights) {
        if (range.first >= 0 && range.last < snippet.text.length) addStyle(SpanStyle(fontWeight = FontWeight.Bold), range.first, range.last + 1)
    }
}
