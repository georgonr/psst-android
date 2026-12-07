/*
 * PSST (R-2612): a pill for the folder and topic tabs (looks like the room list filter chips, with long press).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.Surface
import io.element.android.libraries.designsystem.theme.components.Text

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PsstChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    dimmed: Boolean = false,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            // PSST (R-2701-UX, B1): boundary ≥ 3:1 against the page (borderInteractivePrimary 3.50 / 3.51:1)
            .border(1.dp, if (selected) Color.Transparent else ElementTheme.colors.borderInteractivePrimary, CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = CircleShape,
        color = if (selected) ElementTheme.colors.bgActionPrimaryRest else ElementTheme.colors.bgCanvasDefault,
    ) {
        Text(
            text = text,
            style = ElementTheme.typography.fontBodyMdRegular,
            color = when {
                selected -> ElementTheme.colors.textOnSolidPrimary
                dimmed -> ElementTheme.colors.textSecondary
                else -> ElementTheme.colors.textPrimary
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}
