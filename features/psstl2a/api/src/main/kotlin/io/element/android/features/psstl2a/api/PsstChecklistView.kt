/*
 * PSST (R-2612, L2-08): a checklist message in the timeline — items with checkboxes, who ticked them, add item.
 * Ticking toggles the own reaction "✅ <item>", adding sends "➕ <item>" (same as iOS); other clients show the text body
 * and the reaction chips.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.Checkbox
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.psstl2a.PsstChecklistState
import java.text.DateFormat
import java.util.Date

@Composable
fun PsstChecklistView(
    state: PsstChecklistState,
    ownUserId: String?,
    senderName: (String) -> String,
    onToggleReaction: (key: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var newItem by remember { mutableStateOf("") }
    var isAdding by remember { mutableStateOf(false) }
    Column(modifier = modifier.widthIn(min = 220.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "📋 " + state.checklist.title.ifEmpty { stringResource(R.string.psst_checklist) },
                style = ElementTheme.typography.fontBodyLgMedium,
                color = ElementTheme.colors.textPrimary,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = "  " + stringResource(R.string.psst_checklist_progress, state.doneCount, state.items.size),
                style = ElementTheme.typography.fontBodySmRegular,
                color = ElementTheme.colors.textSecondary,
            )
        }
        for (item in state.items) {
            val tickedByMe = ownUserId != null && item.isTicked(ownUserId)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = ownUserId != null) { onToggleReaction(item.tickKey) },
            ) {
                Checkbox(
                    checked = item.isDone,
                    onCheckedChange = if (ownUserId != null) { _ -> onToggleReaction(item.tickKey) } else null,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.text,
                        style = ElementTheme.typography.fontBodyMdRegular,
                        color = ElementTheme.colors.textPrimary,
                        textDecoration = if (item.isDone) TextDecoration.LineThrough else null,
                    )
                    val last = item.ticks.lastOrNull()
                    val addedBy = item.addedBy
                    val subtitle = when {
                        last != null -> stringResource(
                            R.string.psst_checklist_ticked_by,
                            item.ticks.joinToString { senderName(it.userID) },
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last.date)),
                        )
                        addedBy != null -> stringResource(R.string.psst_checklist_added_by, senderName(addedBy))
                        else -> null
                    }
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = ElementTheme.typography.fontBodyXsRegular,
                            color = if (tickedByMe) ElementTheme.colors.textActionAccent else ElementTheme.colors.textSecondary,
                        )
                    }
                }
            }
        }
        if (ownUserId != null && state.canAdd(ownUserId)) {
            if (isAdding) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = newItem,
                        onValueChange = { newItem = it },
                        placeholder = stringResource(R.string.psst_checklist_item_placeholder),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = stringResource(R.string.psst_checklist_add),
                        enabled = state.addReactionKey(newItem, ownUserId) != null,
                        onClick = {
                            state.addReactionKey(newItem, ownUserId)?.let(onToggleReaction)
                            newItem = ""
                            isAdding = false
                        },
                    )
                }
            } else {
                TextButton(
                    text = stringResource(R.string.psst_checklist_add_item),
                    onClick = { isAdding = true },
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
