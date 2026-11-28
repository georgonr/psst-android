/*
 * PSST (D99): "Link with LoRa" row in the details of a 1:1 chat. See PsstLoRaLinkPresenter.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.roomdetails.impl.psst.lora

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.api.PsstLoRaLinkStatus
import io.element.android.features.roomdetails.impl.R
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import java.text.DateFormat
import java.util.Date

@Composable
fun PsstLoRaLinkSection(state: PsstLoRaLinkState?, modifier: Modifier = Modifier) {
    state ?: return
    PreferenceCategory(modifier = modifier, title = stringResource(R.string.psst_lora_dm_link_section)) {
        ListItem(
            leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Key())),
            trailingContent = if (state.isSending) ListItemContent.Custom { CircularProgressIndicator(modifier = Modifier.size(20.dp)) } else null,
            enabled = !state.isSending,
            onClick = { state.eventSink(PsstLoRaLinkEvent.SendCard) },
        ) { Text(stringResource(R.string.psst_lora_dm_link_action)) }
        val status = state.status
        val parts = buildList {
            add(stringResource(R.string.psst_lora_dm_link_footer))
            val linkedNode = status.linkedNode
            add(
                if (linkedNode != null) {
                    stringResource(R.string.psst_lora_dm_link_status_linked, linkedNode, status.fingerprint.orEmpty())
                } else {
                    stringResource(R.string.psst_lora_dm_link_status_not_yet)
                }
            )
            status.cardSentAtMs?.let {
                add(stringResource(R.string.psst_lora_dm_link_status_sent, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))))
            }
        }
        Text(
            text = parts.joinToString(" "),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = ElementTheme.typography.fontBodySmRegular,
            color = ElementTheme.colors.textSecondary,
        )
    }
    state.result?.let { result ->
        ErrorDialog(
            title = stringResource(R.string.psst_lora_dm_link_section),
            content = stringResource(
                when (result) {
                    PsstLoRaLinkResult.Sent -> R.string.psst_lora_dm_link_result_sent
                    PsstLoRaLinkResult.Failed -> R.string.psst_lora_dm_link_result_failed
                    PsstLoRaLinkResult.NoRadio -> R.string.psst_lora_dm_link_result_no_radio
                    PsstLoRaLinkResult.NotEncrypted -> R.string.psst_lora_dm_link_result_not_encrypted
                }
            ),
            onSubmit = { state.eventSink(PsstLoRaLinkEvent.DismissResult) },
        )
    }
}

@PreviewsDayNight
@Composable
internal fun PsstLoRaLinkSectionPreview() = ElementPreview {
    PsstLoRaLinkSection(aPsstLoRaLinkState(status = PsstLoRaLinkStatus("!ea251718", "AB12 CD34 EF56 7890", 0)))
}
