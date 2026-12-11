/*
 * PSST (LORA-CORE): the LoRa screen (SPEC §7) — device card, "Kontakty v dosahu", "Kanály", "Iné LoRa správy" — the
 * device search (Bluetooth permissions are requested only here: API 31+ BLUETOOTH_SCAN "neverForLocation" +
 * BLUETOOTH_CONNECT; API ≤ 30 the system needs ACCESS_FINE_LOCATION for BLE scan results) and the view of one public /
 * hashtag channel or unknown sender with a simple compose for channels.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.impl.ChannelError
import io.element.android.features.lora.impl.R
import io.element.android.features.lora.impl.RadioPhase
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.dialogs.TextFieldDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.psstcore.Battery
import io.element.android.libraries.psstcore.ChannelKind
import io.element.android.libraries.psstcore.LoRaMessageStatus
import io.element.android.libraries.psstcore.StoredLoRaMessage
import io.element.android.libraries.psstcore.Utf8
import io.element.android.libraries.ui.strings.CommonStrings
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** "-75 dBm / 6,5 dB" (either part may be missing); null when nothing is known. */
fun signalText(rssi: Int?, snr: Float?): String? {
    val parts = listOfNotNull(rssi?.let { "$it dBm" }, snr?.let { String.format(Locale.getDefault(), "%.1f dB", it) })
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" / ")
}

/** Permissions LoRa needs for a scan on this Android version. */
internal fun loraScanPermissions(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
} else {
    listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

@Composable
internal fun LoRaScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(titleStr = title, navigationIcon = { BackButton(onClick = onBackClick) }) },
        content = content,
    )
}

@Composable
private fun FooterText(text: String, critical: Boolean = false) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = ElementTheme.typography.fontBodySmRegular,
        color = if (critical) ElementTheme.colors.textCriticalPrimary else ElementTheme.colors.textSecondary,
    )
}

@Composable
private fun phaseText(phase: RadioPhase): String = when (phase) {
    RadioPhase.Ready -> stringResource(R.string.psst_lora_state_connected)
    RadioPhase.Connecting -> stringResource(R.string.psst_lora_state_connecting)
    RadioPhase.BluetoothOff -> stringResource(R.string.psst_lora_state_bt_off)
    RadioPhase.Unsupported -> stringResource(R.string.psst_lora_bt_unsupported)
    RadioPhase.PermissionMissing -> stringResource(R.string.psst_lora_bt_rationale)
    RadioPhase.NoDevice, RadioPhase.Disconnected -> stringResource(R.string.psst_lora_state_disconnected)
}

@Composable
fun LoRaRootView(
    state: LoRaState,
    onBackClick: () -> Unit,
    onFindClick: () -> Unit,
    onConversationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var hashtagDialog by rememberSaveable { mutableStateOf(false) }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { state.eventSink(LoRaEvent.Reconnect) }
    LoRaScaffold(title = stringResource(R.string.psst_lora_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            // 1. device
            item {
                val radio = state.radio
                val self = radio.snapshot.selfInfo
                PreferenceCategory(title = stringResource(R.string.psst_lora_device), showTopDivider = false) {
                    if (radio.phase == RadioPhase.NoDevice) {
                        FooterText(stringResource(R.string.psst_lora_pin_hint))
                        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Button(text = stringResource(R.string.psst_lora_find), onClick = onFindClick)
                        }
                    } else {
                        ListItem(
                            leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Host())),
                            supportingContent = { Text(phaseText(radio.phase)) },
                        ) { Text(self?.name ?: radio.deviceName.orEmpty()) }
                        if (radio.phase == RadioPhase.Ready) {
                            radio.snapshot.deviceInfo?.firmwareVersion?.takeIf { it.isNotEmpty() }?.let {
                                ListItem(supportingContent = { Text(it) }) { Text(stringResource(R.string.psst_lora_firmware)) }
                            }
                            radio.snapshot.batteryMilliVolts?.let { mv ->
                                val pct = Battery.percent(mv)
                                ListItem(supportingContent = { Text(listOfNotNull(pct?.let { "$it %" }, "$mv mV").joinToString(" · ")) }) {
                                    Text(stringResource(R.string.psst_lora_battery))
                                }
                            }
                            signalText(radio.snapshot.lastRssi, radio.snapshot.lastSnr)?.let {
                                ListItem(supportingContent = { Text(it) }) { Text(stringResource(R.string.psst_lora_signal)) }
                            }
                            self?.let { s ->
                                val line = if (radio.presetJustSet) {
                                    stringResource(R.string.psst_lora_preset_set)
                                } else {
                                    String.format(
                                        Locale.getDefault(),
                                        "%.3f MHz · BW %.1f kHz · SF %d · CR %d",
                                        s.radio.freqKhz / 1000.0,
                                        s.radio.bwHz / 1000.0,
                                        s.radio.sf,
                                        s.radio.cr,
                                    )
                                }
                                FooterText(line)
                            }
                        }
                        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (radio.phase) {
                                RadioPhase.Ready, RadioPhase.Connecting -> OutlinedButton(
                                    text = stringResource(R.string.psst_lora_disconnect),
                                    size = ButtonSize.Small,
                                    onClick = { state.eventSink(LoRaEvent.Disconnect) },
                                )
                                RadioPhase.BluetoothOff -> Button(
                                    text = stringResource(R.string.psst_lora_bt_turn_on),
                                    size = ButtonSize.Small,
                                    onClick = { runCatching { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } },
                                )
                                else -> Button(text = stringResource(R.string.psst_lora_find), size = ButtonSize.Small, onClick = onFindClick)
                            }
                            TextButton(
                                text = stringResource(R.string.psst_lora_forget),
                                size = ButtonSize.Small,
                                destructive = true,
                                onClick = { state.eventSink(LoRaEvent.Forget) },
                            )
                        }
                        if (radio.phase == RadioPhase.Connecting) FooterText(stringResource(R.string.psst_lora_pin_hint))
                    }
                }
            }
            // 2. contacts in range
            if (state.contacts.isNotEmpty()) {
                item { PreferenceCategory(title = stringResource(R.string.psst_lora_contacts_in_range)) {} }
                items(state.contacts, key = { "c" + it.publicKeyHex }) { c ->
                    val hops = if (c.hops < 0) stringResource(R.string.psst_lora_hops_flood) else stringResource(R.string.psst_lora_hops, c.hops)
                    val time = if (c.lastHeardMs > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.lastHeardMs)) else null
                    ListItem(
                        supportingContent = {
                            Text(listOfNotNull(c.psstName?.let { "psst: $it" }, hops, c.snr?.let { signalText(null, it) }, time).joinToString(" · "))
                        },
                    ) { Text(c.name.ifEmpty { c.publicKeyHex.take(8) }) }
                }
            }
            // 3. channels
            item {
                PreferenceCategory(title = stringResource(R.string.psst_lora_channels)) {
                    state.channels.forEach { ch ->
                        val badge = when (ch.kind) {
                            ChannelKind.Private -> stringResource(R.string.psst_lora_kind_private) + " 🔒"
                            ChannelKind.Public -> stringResource(R.string.psst_lora_kind_public) + " ⚠️"
                            ChannelKind.Hashtag -> stringResource(R.string.psst_lora_kind_hashtag) + " ⚠️"
                            ChannelKind.Empty -> ""
                        }
                        ListItem(
                            supportingContent = { Text(listOfNotNull(badge, ch.linkedRoomName?.takeIf { it.isNotEmpty() }?.let { "🔗 $it" }).joinToString(" · ")) },
                            trailingContent = ListItemContent.Custom {
                                IconButton(onClick = { state.eventSink(LoRaEvent.RemoveChannel(ch.index)) }) {
                                    Icon(CompoundIcons.Delete(), contentDescription = stringResource(R.string.psst_lora_remove_channel))
                                }
                            },
                            onClick = if (ch.kind == ChannelKind.Public || ch.kind == ChannelKind.Hashtag) {
                                { onConversationClick("ch:${ch.secretHex}") }
                            } else {
                                null
                            },
                        ) { Text(ch.name) }
                    }
                    if (state.radio.isReady) {
                        if (state.channels.none { it.kind == ChannelKind.Public }) {
                            ListItem(onClick = { state.eventSink(LoRaEvent.JoinPublic) }) { Text(stringResource(R.string.psst_lora_join_public)) }
                        }
                        ListItem(onClick = { hashtagDialog = true }) { Text(stringResource(R.string.psst_lora_join_hashtag)) }
                    }
                    FooterText(stringResource(R.string.psst_lora_public_warning))
                }
            }
            // 4. other LoRa messages
            if (state.conversations.any { it.messages.isNotEmpty() || it.isOpenChannel }) {
                item { PreferenceCategory(title = stringResource(R.string.psst_lora_other_messages)) {} }
                items(state.conversations, key = { "o" + it.key }) { c ->
                    ListItem(
                        supportingContent = c.messages.lastOrNull()?.let { m -> { Text(m.text, maxLines = 1) } },
                        onClick = { onConversationClick(c.key) },
                    ) { Text(c.title) }
                }
            }
        }
    }
    if (hashtagDialog) {
        TextFieldDialog(
            title = stringResource(R.string.psst_lora_join_hashtag),
            value = "#",
            placeholder = stringResource(R.string.psst_lora_hashtag_hint),
            validation = { io.element.android.libraries.psstcore.PsstChannels.normalizeHashtag(it.orEmpty()) != null },
            content = stringResource(R.string.psst_lora_public_warning),
            submitText = stringResource(R.string.psst_lora_join),
            onSubmit = {
                hashtagDialog = false
                state.eventSink(LoRaEvent.JoinHashtag(it))
            },
            onDismissRequest = { hashtagDialog = false },
        )
    }
    state.channelError?.let { e ->
        ErrorDialog(
            content = when (e) {
                ChannelError.NoFreeSlot -> stringResource(R.string.psst_lora_no_slot)
                ChannelError.NoRadio -> stringResource(R.string.psst_lora_state_disconnected)
                ChannelError.NotEncrypted, ChannelError.Failed -> stringResource(CommonStrings.error_unknown)
            },
            onSubmit = { state.eventSink(LoRaEvent.DismissError) },
        )
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun LoRaScanView(
    state: LoRaState,
    onBackClick: () -> Unit,
    onRadioSelected: (io.element.android.features.lora.impl.ble.DiscoveredRadio) -> Unit,
    modifier: Modifier = Modifier,
) {
    val permissions = rememberMultiplePermissionsState(loraScanPermissions())
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(permissions.allPermissionsGranted) {
        if (permissions.allPermissionsGranted) {
            state.eventSink(LoRaEvent.StartScan)
        } else if (!asked) {
            asked = true
            permissions.launchMultiplePermissionRequest()
        }
    }
    DisposableEffect(Unit) { onDispose { state.eventSink(LoRaEvent.StopScan) } }
    LoRaScaffold(title = stringResource(R.string.psst_lora_find), onBackClick = onBackClick, modifier = modifier) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (!permissions.allPermissionsGranted) {
                item {
                    FooterText(stringResource(R.string.psst_lora_bt_rationale))
                    Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Button(text = stringResource(R.string.psst_lora_find), onClick = { permissions.launchMultiplePermissionRequest() })
                    }
                }
            } else {
                if (state.radio.phase == RadioPhase.BluetoothOff) item { FooterText(stringResource(R.string.psst_lora_state_bt_off)) }
                if (state.radios.isEmpty()) {
                    item {
                        ListItem(leadingContent = ListItemContent.Custom { CircularProgressIndicator(modifier = Modifier.size(20.dp)) }) {
                            Text(stringResource(R.string.psst_lora_searching))
                        }
                    }
                }
                items(state.radios, key = { it.address }) { r ->
                    ListItem(
                        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Host())),
                        trailingContent = ListItemContent.Text("${r.rssi} dBm"),
                        supportingContent = { Text(if (r.isPsstCore) "psstCore" else "MeshCore") },
                        onClick = { onRadioSelected(r) },
                    ) { Text(r.displayName) }
                }
            }
            item { FooterText(stringResource(R.string.psst_lora_pin_hint)) }
        }
    }
}

@Composable
fun LoRaConversationView(
    state: LoRaState,
    conversationKey: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = state.conversations.firstOrNull { it.key == conversationKey }
    var text by rememberSaveable { mutableStateOf("") }
    LoRaScaffold(title = c?.title ?: stringResource(R.string.psst_lora_other_messages), onBackClick = onBackClick, modifier = modifier) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (c?.isOpenChannel == true) FooterText(stringResource(R.string.psst_lora_public_warning), critical = true)
            LazyColumn(modifier = Modifier.weight(1f), reverseLayout = true) {
                items(c?.messages.orEmpty().asReversed(), key = { it.id }) { m -> MessageBubble(m, onResend = { state.eventSink(LoRaEvent.Resend(m.id)) }) }
            }
            val secret = c?.channelSecretHex
            if (secret != null) {
                val bytes = Utf8.byteLength(text.trim())
                Row(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.weight(1f),
                        placeholder = stringResource(R.string.psst_lora_message_hint),
                        maxLines = 4,
                    )
                    IconButton(
                        onClick = {
                            state.eventSink(LoRaEvent.SendToChannel(conversationKey, secret, text.trim()))
                            text = ""
                        },
                        enabled = bytes in 1..state.channelMaxBytes && state.radio.isReady,
                    ) {
                        Icon(CompoundIcons.SendSolid(), contentDescription = stringResource(CommonStrings.action_send))
                    }
                }
                FooterText(
                    if (bytes > state.channelMaxBytes) stringResource(R.string.psst_lora_too_long, bytes, state.channelMaxBytes) else "$bytes/${state.channelMaxBytes} B",
                    critical = bytes > state.channelMaxBytes,
                )
            }
        }
    }
}

@Composable
private fun MessageBubble(m: StoredLoRaMessage, onResend: () -> Unit) {
    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(m.timestampMs))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (m.outgoing) ElementTheme.colors.bgAccentSubtle else ElementTheme.colors.bgSubtleSecondary)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (!m.outgoing) m.senderName?.let { Text(it, style = ElementTheme.typography.fontBodySmMedium) }
            Text(m.text, style = ElementTheme.typography.fontBodyLgRegular)
            val status = when (m.status) {
                LoRaMessageStatus.Sending -> stringResource(R.string.psst_lora_status_sending)
                LoRaMessageStatus.Sent -> stringResource(R.string.psst_lora_status_sent)
                LoRaMessageStatus.Delivered -> stringResource(R.string.psst_lora_status_delivered)
                LoRaMessageStatus.NotDelivered -> stringResource(R.string.psst_lora_status_not_delivered)
                LoRaMessageStatus.Received -> null
            }
            Text(
                listOfNotNull(stringResource(R.string.psst_lora_label_lora), status, signalText(m.rssi, m.snr), time).joinToString(" · "),
                style = ElementTheme.typography.fontBodyXsRegular,
                color = ElementTheme.colors.textSecondary,
            )
            if (m.status == LoRaMessageStatus.NotDelivered) {
                TextButton(text = stringResource(R.string.psst_lora_resend), size = ButtonSize.Small, onClick = onResend)
            }
        }
    }
}
