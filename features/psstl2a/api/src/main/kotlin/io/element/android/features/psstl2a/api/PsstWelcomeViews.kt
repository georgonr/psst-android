/*
 * PSST (R-2701, B1): the welcome message editor (group/channel details, community settings) and the welcome card.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.api

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Surface
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.designsystem.theme.components.TextFieldValidity
import io.element.android.libraries.psstl2a.PsstWelcomeMessage
import io.element.android.libraries.ui.strings.CommonStrings

/** Full-screen editor: [onSave] with the text, or null to turn the welcome off. */
@Composable
fun PsstWelcomeEditorDialog(
    initialText: String,
    isEnabled: Boolean,
    isSaving: Boolean,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }
    val length = text.codePointCount(0, text.length)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = ElementTheme.colors.bgCanvasDefault) {
            Column(modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    TextButton(text = stringResource(CommonStrings.action_cancel), onClick = onDismiss)
                    Text(
                        text = stringResource(R.string.psst_welcome_title),
                        style = ElementTheme.typography.fontHeadingSmMedium,
                        color = ElementTheme.colors.textPrimary,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    TextButton(
                        text = stringResource(R.string.psst_welcome_save),
                        enabled = !isSaving && PsstWelcomeMessage.normalizedBody(text) != null && length <= PsstWelcomeMessage.MAX_LENGTH,
                        onClick = { onSave(text) },
                    )
                }
                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    TextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = stringResource(R.string.psst_welcome_editor_placeholder),
                        minLines = 4,
                        supportingText = stringResource(R.string.psst_welcome_editor_counter, length, PsstWelcomeMessage.MAX_LENGTH),
                        validity = if (length > PsstWelcomeMessage.MAX_LENGTH) TextFieldValidity.Invalid else TextFieldValidity.None,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "🔒 " + stringResource(R.string.psst_welcome_editor_footer),
                        style = ElementTheme.typography.fontBodySmRegular,
                        color = ElementTheme.colors.textSecondary,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    if (isEnabled) {
                        TextButton(
                            text = stringResource(R.string.psst_welcome_turn_off),
                            enabled = !isSaving,
                            destructive = true,
                            onClick = { onSave(null) },
                        )
                    }
                }
            }
        }
    }
}

/** The card a new member sees at the top of the room (not unread, no notification; closing it is remembered). */
@Composable
fun PsstWelcomeCard(text: String, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = ElementTheme.colors.bgSubtleSecondary,
    ) {
        Row(modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "👋 " + stringResource(R.string.psst_welcome_card_title),
                    style = ElementTheme.typography.fontBodyMdMedium,
                    color = ElementTheme.colors.textPrimary,
                )
                Text(
                    text = text,
                    style = ElementTheme.typography.fontBodyMdRegular,
                    color = ElementTheme.colors.textPrimary,
                    modifier = Modifier.padding(top = 4.dp).heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                )
            }
            IconButton(onClick = onClose) {
                Icon(imageVector = CompoundIcons.Close(), contentDescription = stringResource(R.string.psst_welcome_card_close))
            }
        }
    }
}
