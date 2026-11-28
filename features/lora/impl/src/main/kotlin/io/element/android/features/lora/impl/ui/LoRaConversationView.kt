/*
 * PSST (D99): one LoRa conversation (a channel or a node) — encryption note, messages with encryption badge and
 * delivery state, composer with the byte counter: 200 bytes plain Meshtastic text, 1535 bytes psst encrypted
 * (8 LoRa packets).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.impl.R
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Switch
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.psstmesh.ClientState
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.DeliveryState
import io.element.android.libraries.psstmesh.LabFormat
import io.element.android.libraries.psstmesh.LoRaMessage
import io.element.android.libraries.psstmesh.MeshClient
import io.element.android.libraries.psstmesh.MeshNode
import io.element.android.libraries.psstmesh.MessageSecurity
import java.text.DateFormat
import java.util.Date

@Composable
fun LoRaConversationView(
    state: LoRaState,
    conversation: Conversation,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val messages = remember(state) { state.messagesOf(conversation) }
    val linked = conversation is Conversation.Direct && state.isLinked(conversation.node)
    var text by rememberSaveable { mutableStateOf("") }
    var encrypted by rememberSaveable { mutableStateOf(true) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    val useEncryption = linked && encrypted
    val limit = if (useEncryption) LabFormat.maxTextBytes() else MeshClient.MAX_PLAIN_TEXT_BYTES
    val bytes = MeshClient.utf8Size(text)
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size) }

    LoRaScaffold(title = conversationTitle(state, conversation), onBackClick = onBackClick, modifier = modifier) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { SecurityNote(state, conversation, linked) }
                items(messages, key = { it.id }) { m -> MessageBubble(state, m) }
            }
            Composer(
                text = text,
                onTextChange = { text = it },
                linked = linked,
                encrypted = encrypted,
                onEncryptedChange = { encrypted = it },
                bytes = bytes,
                limit = limit,
                useEncryption = useEncryption,
                ready = state.clientState == ClientState.Ready,
                onSend = {
                    val e = state.send(text, conversation, useEncryption)
                    if (e == null) text = "" else error = e
                },
            )
        }
    }
    error?.let { e ->
        ErrorDialog(title = stringResource(R.string.psst_lora_send_failed), content = sendErrorText(e), onSubmit = { error = null })
    }
}

@Composable
private fun SecurityNote(state: LoRaState, conversation: Conversation, linked: Boolean) {
    val (security, note) = when (conversation) {
        is Conversation.Channel -> (state.channel(conversation.index)?.security ?: MessageSecurity.MeshtasticChannel) to
            stringResource(R.string.psst_lora_note_channel)
        is Conversation.Direct -> if (linked) {
            MessageSecurity.PsstE2E to stringResource(R.string.psst_lora_note_linked, state.nodeTitle(conversation.node))
        } else {
            val pki = state.nodes.firstOrNull { it.num == conversation.node }?.hasPkiKey == true
            (if (pki) MessageSecurity.MeshtasticPki else MessageSecurity.MeshtasticChannel) to stringResource(R.string.psst_lora_note_unlinked)
        }
    }
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .background(ElementTheme.colors.bgSubtleSecondary, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SecurityBadge(security)
        Text(note, style = ElementTheme.typography.fontBodySmRegular, color = ElementTheme.colors.textSecondary)
    }
}

@Composable
private fun MessageBubble(state: LoRaState, m: LoRaMessage) {
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = if (m.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start, modifier = Modifier.widthIn(max = 320.dp)) {
            if (!m.outgoing && m.conversation is Conversation.Channel) {
                Text(state.nodeTitle(m.fromNode), style = ElementTheme.typography.fontBodySmMedium)
            }
            Text(
                text = m.text,
                modifier = Modifier
                    .background(
                        if (m.outgoing) ElementTheme.colors.bgActionPrimaryRest.copy(alpha = 0.18f) else ElementTheme.colors.bgSubtleSecondary,
                        RoundedCornerShape(14.dp),
                    )
                    .padding(10.dp),
                style = ElementTheme.typography.fontBodyMdRegular,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SecurityBadge(m.security)
                if (m.chunks >
                    1) {
                        Text(
                            stringResource(R.string.psst_lora_packets, m.chunks),
                            style = ElementTheme.typography.fontBodyXsRegular,
                            color = ElementTheme.colors.textSecondary
                        )
                    }
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(m.date)),
                    style = ElementTheme.typography.fontBodyXsRegular,
                    color = ElementTheme.colors.textSecondary
                )
                if (m.outgoing) DeliveryLabel(m.state, m.chunks, m.ackedPacketIds.size)
                if (!m.outgoing) {
                    m.rxSnr?.takeIf { it != 0f }?.let {
                    Text(
                        stringResource(R.string.psst_lora_snr, "%.1f".format(it)),
                        style = ElementTheme.typography.fontBodyXsRegular,
                        color = ElementTheme.colors.textSecondary
                    )
                }
                }
            }
        }
    }
}

@Composable
private fun Composer(
    text: String,
    onTextChange: (String) -> Unit,
    linked: Boolean,
    encrypted: Boolean,
    onEncryptedChange: (Boolean) -> Unit,
    bytes: Int,
    limit: Int,
    useEncryption: Boolean,
    ready: Boolean,
    onSend: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (linked) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (encrypted) CompoundIcons.LockSolid() else CompoundIcons.LockOff(), contentDescription = null)
                Text(stringResource(R.string.psst_lora_composer_encryption), modifier = Modifier.weight(1f).padding(start = 8.dp))
                Switch(checked = encrypted, onCheckedChange = onEncryptedChange)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.weight(1f),
                placeholder = stringResource(R.string.psst_lora_composer_placeholder),
                maxLines = 5,
            )
            IconButton(onClick = onSend, enabled = text.isNotEmpty() && bytes <= limit && ready) {
                Icon(CompoundIcons.SendSolid(), contentDescription = stringResource(R.string.psst_lora_action_send))
            }
        }
        Row {
            Text(
                if (ready) "" else stringResource(R.string.psst_lora_not_connected),
                style = ElementTheme.typography.fontBodyXsRegular,
                color = ElementTheme.colors.textSecondary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (useEncryption) {
                    stringResource(R.string.psst_lora_counter_encrypted, bytes, limit, LabFormat.framesFor(bytes))
                } else {
                    stringResource(R.string.psst_lora_counter_plain, bytes, limit)
                },
                style = ElementTheme.typography.fontBodyXsRegular,
                color = if (bytes > limit) ElementTheme.colors.textCriticalPrimary else ElementTheme.colors.textSecondary,
            )
        }
    }
}

@PreviewsDayNight
@Composable
internal fun LoRaConversationViewPreview() = ElementPreview {
    val node = 0xea251718L
    LoRaConversationView(
        state = aLoRaState(
            clientState = ClientState.Ready,
            nodes = listOf(MeshNode(node, longName = "geo", hasPkiKey = true)),
            messages = listOf(
                LoRaMessage("1", Conversation.Direct(node), true, 1, "Ahoj", 0, MessageSecurity.MeshtasticPki, DeliveryState.Delivered, listOf(1), listOf(1)),
                LoRaMessage("2", Conversation.Direct(node), false, node, "Čau", 0, MessageSecurity.MeshtasticPki, DeliveryState.Delivered, listOf(2)),
            ),
        ),
        conversation = Conversation.Direct(node),
        onBackClick = {},
    )
}
