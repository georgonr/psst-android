/*
 * PSST (D99): LoRa root screen — radio (connection, battery, region), conversations, psst encryption (key, QR,
 * linked contacts), explainer. Everything inside LoRa is pushed on the LoRa flow's own back stack (no dialogs or
 * sheets attached to list rows), so list updates never dismiss anything (iOS L1c).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.impl.R
import io.element.android.features.lora.impl.ble.BluetoothProblem
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.ListItemStyle
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.psstmesh.ClientState
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.MeshNode

@Composable
fun LoRaRootView(
    state: LoRaState,
    onBackClick: () -> Unit,
    onScanClick: () -> Unit,
    onConversationClick: (Conversation) -> Unit,
    onNodesClick: () -> Unit,
    onMyCardClick: () -> Unit,
    onLinkCardClick: () -> Unit,
    onPeersClick: () -> Unit,
    onSecurityClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { state.eventSink(LoRaEvent.Opened) }
    LoRaScaffold(title = stringResource(R.string.psst_lora_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            item { DeviceSection(state, onScanClick) }
            item {
                PreferenceCategory(title = stringResource(R.string.psst_lora_conversations_header)) {
                    Column {
                        state.conversations.forEach { c -> ConversationRow(state, c, onConversationClick) }
                        ListItem(
                            leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.ChatNew())),
                            onClick = onNodesClick,
                        ) { Text(stringResource(R.string.psst_lora_new_direct)) }
                    }
                }
            }
            item {
                PreferenceCategory(title = stringResource(R.string.psst_lora_encryption_header)) {
                    ListItem(leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.QrCode())), onClick = onMyCardClick) {
                        Text(stringResource(R.string.psst_lora_my_key))
                    }
                    ListItem(leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.TakePhoto())), onClick = onLinkCardClick) {
                        Text(stringResource(R.string.psst_lora_link_qr))
                    }
                    ListItem(leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Key())), onClick = onPeersClick) {
                        Text(stringResource(R.string.psst_lora_linked_contacts, state.peers.size))
                    }
                    FooterText(stringResource(R.string.psst_lora_encryption_footer))
                }
            }
            item {
                PreferenceCategory {
                    ListItem(leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Info())), onClick = onSecurityClick) {
                        Text(stringResource(R.string.psst_lora_how_encrypted))
                    }
                }
            }
        }
    }
}

@Composable
internal fun FooterText(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = ElementTheme.typography.fontBodySmRegular,
        color = ElementTheme.colors.textSecondary,
    )
}

@Composable
private fun DeviceSection(state: LoRaState, onScanClick: () -> Unit) {
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { state.eventSink(LoRaEvent.Reconnect) }
    PreferenceCategory(title = stringResource(R.string.psst_lora_device_header), showTopDivider = false) {
        state.bluetoothProblem?.let { problem ->
            ListItem(
                leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Warning()), tintColor = ElementTheme.colors.iconCriticalPrimary),
                supportingContent = if (problem == BluetoothProblem.Off) {
                    { Text(stringResource(R.string.psst_lora_action_bt_on)) }
                } else {
                    null
                },
                onClick = if (problem == BluetoothProblem.Off) {
                    { runCatching { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } }
                } else {
                    null
                },
            ) {
                Text(
                    when (problem) {
                        BluetoothProblem.Off -> stringResource(R.string.psst_lora_bt_off)
                        BluetoothProblem.Unsupported -> stringResource(R.string.psst_lora_bt_unsupported)
                        BluetoothProblem.PermissionMissing -> stringResource(R.string.psst_lora_bt_permission)
                    }
                )
            }
        }
        val ready = state.clientState == ClientState.Ready
        ListItem(
            leadingContent = ListItemContent.Icon(
                IconSource.Vector(if (ready) CompoundIcons.CheckCircleSolid() else CompoundIcons.Offline()),
                tintColor = if (ready) ElementTheme.colors.iconSuccessPrimary else ElementTheme.colors.iconSecondary,
            ),
            supportingContent = {
                Column {
                    Text(clientStateText(state.clientState))
                    if (ready) state.myNode?.let { Text("${it.displayName} · ${it.userId}") }
                    state.battery?.let {
                        Text(if (it > 100) stringResource(R.string.psst_lora_battery_powered) else stringResource(R.string.psst_lora_battery, it))
                    }
                }
            },
        ) { Text(state.rememberedDeviceName ?: stringResource(R.string.psst_lora_device_none)) }
        if (ready) {
            state.region?.let { region ->
                ListItem(supportingContent = { Text("$region · ${state.modemPreset.orEmpty()}") }) { Text(stringResource(R.string.psst_lora_region)) }
                if (region == "UNSET") FooterText(stringResource(R.string.psst_lora_region_unset))
            }
            state.firmware?.let { ListItem(supportingContent = { Text(it) }) { Text(stringResource(R.string.psst_lora_firmware)) } }
            state.bleRssi?.let {
                ListItem(
                supportingContent = { Text(stringResource(R.string.psst_lora_dbm, it)) }
            ) { Text(stringResource(R.string.psst_lora_ble_signal)) }
            }
        }
        when (state.clientState) {
            ClientState.Ready, ClientState.Configuring, ClientState.Connecting ->
                ListItem(style = ListItemStyle.Destructive, onClick = { state.eventSink(LoRaEvent.Disconnect) }) {
                    Text(stringResource(R.string.psst_lora_action_disconnect))
                }
            is ClientState.Disconnected -> if (state.hasRememberedDevice) {
                ListItem(style = ListItemStyle.Primary, onClick = { state.eventSink(LoRaEvent.Reconnect) }) {
                    Text(stringResource(R.string.psst_lora_action_reconnect))
                }
            }
        }
        ListItem(
            leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Search())),
            onClick = onScanClick,
        ) {
            Text(stringResource(if (state.hasRememberedDevice) R.string.psst_lora_action_choose_other else R.string.psst_lora_action_scan))
        }
        if (state.hasRememberedDevice && state.clientState is ClientState.Disconnected) {
            ListItem(style = ListItemStyle.Destructive, onClick = { state.eventSink(LoRaEvent.Forget) }) {
                Text(stringResource(R.string.psst_lora_action_forget))
            }
        }
        state.lastEvent?.let { FooterText(eventText(it)) }
    }
}

@Composable
private fun ConversationRow(state: LoRaState, c: ConversationSummary, onClick: (Conversation) -> Unit) {
    ListItem(
        leadingContent = ListItemContent.Icon(
            IconSource.Vector(if (c.conversation is Conversation.Channel) CompoundIcons.Public() else CompoundIcons.User())
        ),
        trailingContent = if (c.linked) {
            ListItemContent.Icon(IconSource.Vector(CompoundIcons.LockSolid()), tintColor = ElementTheme.colors.iconSuccessPrimary)
        } else {
            null
        },
        supportingContent = c.lastText?.let { { Text(it, maxLines = 1) } },
        onClick = { onClick(c.conversation) },
    ) { Text(conversationTitle(state, c.conversation)) }
}

@Composable
fun LoRaNodesView(
    state: LoRaState,
    onBackClick: () -> Unit,
    onNodeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    LoRaScaffold(title = stringResource(R.string.psst_lora_nodes_title, state.nodes.size), onBackClick = onBackClick, modifier = modifier) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (state.nodes.isEmpty()) item { FooterText(stringResource(R.string.psst_lora_nodes_empty)) }
            items(state.nodes, key = { it.num }) { n -> NodeRow(state, n) { onNodeClick(n.num) } }
        }
    }
}

@Composable
private fun NodeRow(state: LoRaState, node: MeshNode, onClick: () -> Unit) {
    val details = buildList {
        add("${node.userId}${if (node.hwModel.isNotEmpty()) " · ${node.hwModel}" else ""}")
        val parts = buildList {
            add(node.lastHeard?.let { relativeTime(it) } ?: stringResource(R.string.psst_lora_never))
            node.snr?.let { add(stringResource(R.string.psst_lora_snr, "%.1f".format(it))) }
            node.rssi?.let { add(stringResource(R.string.psst_lora_dbm, it)) }
            node.hopsAway?.let { add(hopsText(it)) }
            node.batteryLevel?.let { add(if (it > 100) "⚡" else "$it %") }
        }
        add(parts.joinToString(" · "))
    }
    ListItem(
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Host())),
        trailingContent = if (state.isLinked(node.num)) {
            ListItemContent.Icon(IconSource.Vector(CompoundIcons.LockSolid()), tintColor = ElementTheme.colors.iconSuccessPrimary)
        } else {
            null
        },
        supportingContent = { Column { details.forEach { Text(it) } } },
        onClick = onClick,
    ) {
        Text(if (node.shortName.isNotEmpty()) "${node.displayName} [${node.shortName}]" else node.displayName)
    }
}

@Composable
internal fun relativeTime(epochMs: Long): String =
    android.text.format.DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()

@PreviewsDayNight
@Composable
internal fun LoRaRootViewPreview() = ElementPreview {
    LoRaRootView(
        state = aLoRaState(
            clientState = ClientState.Ready,
            rememberedDeviceName = "Meshtastic_0df0",
            myNode = MeshNode(0xbd460df0, longName = "Blue case 02", shortName = "B02"),
        ),
        onBackClick = {},
        onScanClick = {},
        onConversationClick = {},
        onNodesClick = {},
        onMyCardClick = {},
        onLinkCardClick = {},
        onPeersClick = {},
        onSecurityClick = {},
    )
}

@PreviewsDayNight
@Composable
internal fun LoRaRootViewDisconnectedPreview() = ElementPreview {
    LoRaRootView(
        state = aLoRaState(bluetoothProblem = BluetoothProblem.Off),
        onBackClick = {},
        onScanClick = {},
        onConversationClick = {},
        onNodesClick = {},
        onMyCardClick = {},
        onLinkCardClick = {},
        onPeersClick = {},
        onSecurityClick = {},
    )
}
