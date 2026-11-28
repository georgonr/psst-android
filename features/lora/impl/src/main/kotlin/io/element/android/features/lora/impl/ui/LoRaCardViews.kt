/*
 * PSST (D99): my key + QR code, linking a contact by QR code (camera only while the user scans) or pasted card,
 * linked contacts, encryption explainer.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import android.Manifest
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.impl.R
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.ListItemStyle
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.psstmesh.LabIdentity
import io.element.android.libraries.psstmesh.LabPeer
import io.element.android.libraries.psstmesh.MeshNode
import io.element.android.libraries.psstmesh.PeerCard
import io.element.android.libraries.qrcode.QrCodeCameraView
import io.element.android.libraries.qrcode.QrCodeImage

@Composable
fun LoRaMyCardView(state: LoRaState, onBackClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    LoRaScaffold(title = stringResource(R.string.psst_lora_my_card_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState())) {
            val card = state.myCard
            if (card == null) {
                FooterText(stringResource(R.string.psst_lora_my_card_none))
                return@Column
            }
            Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                QrCodeImage(data = card.encoded, modifier = Modifier.size(260.dp))
            }
            ListItem(supportingContent = { Text(MeshNode.userId(card.nodeNum)) }) { Text(stringResource(R.string.psst_lora_my_card_node)) }
            ListItem(supportingContent = { Text(LabIdentity.fingerprint(card.publicKey)) }) { Text(stringResource(R.string.psst_lora_my_card_fingerprint)) }
            card.matrixUserId?.let { ListItem(supportingContent = { Text(it) }) { Text(stringResource(R.string.psst_lora_my_card_account)) } }
            FooterText(stringResource(R.string.psst_lora_my_card_footer))
            ListItem(
                leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.ShareAndroid())),
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, card.encoded)
                    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                },
            ) { Text(stringResource(R.string.psst_lora_my_card_share)) }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun LoRaLinkCardView(state: LoRaState, onBackClick: () -> Unit, modifier: Modifier = Modifier) {
    var pasted by rememberSaveable { mutableStateOf("") }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var linked by remember { mutableStateOf<PeerCard?>(null) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    // the camera permission is requested only when the user taps "Scan QR code"
    val camera = rememberPermissionState(Manifest.permission.CAMERA)
    var wantCamera by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(wantCamera, camera.status.isGranted) {
        if (wantCamera && camera.status.isGranted) {
            scanning = true
            wantCamera = false
        }
    }

    fun handle(text: String) {
        val card = state.linkCard(text)
        linked = card
        invalid = card == null
        result = card?.encoded
    }

    LoRaScaffold(title = stringResource(R.string.psst_lora_link_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState())) {
            PreferenceCategory(showTopDivider = false) {
                if (scanning) {
                    QrCodeCameraView(
                        onScanQrCode = { bytes ->
                            val code = String(bytes, Charsets.UTF_8)
                            if (code.contains(PeerCard.PREFIX)) {
                                scanning = false
                                handle(code)
                            }
                        },
                        isScanning = scanning,
                        modifier = Modifier.fillMaxWidth().height(300.dp),
                    )
                    ListItem(onClick = { scanning = false }) { Text(stringResource(R.string.psst_lora_link_stop_scan)) }
                } else {
                    ListItem(
                        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.TakePhoto())),
                        style = ListItemStyle.Primary,
                        onClick = {
                            if (camera.status.isGranted) {
                                scanning = true
                            } else {
                                wantCamera = true
                                camera.launchPermissionRequest()
                            }
                        },
                    ) { Text(stringResource(R.string.psst_lora_link_scan)) }
                }
                if (wantCamera && !camera.status.isGranted) FooterText(stringResource(R.string.psst_lora_link_camera_denied))
                FooterText(stringResource(R.string.psst_lora_link_camera_footer))
            }
            PreferenceCategory(title = stringResource(R.string.psst_lora_link_paste_header)) {
                Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(value = pasted, onValueChange = { pasted = it }, placeholder = "psstlab1:…", modifier = Modifier.fillMaxWidth(), maxLines = 4)
                    Button(text = stringResource(R.string.psst_lora_link_action), onClick = { handle(pasted) }, enabled = pasted.contains(PeerCard.PREFIX))
                }
            }
            val card = linked ?: result?.let { PeerCard.find(it) }
            when {
                card != null -> FooterText(
                    stringResource(
                        R.string.psst_lora_link_done,
                        card.name.ifEmpty { MeshNode.userId(card.nodeNum) },
                        MeshNode.userId(card.nodeNum),
                        LabIdentity.fingerprint(card.publicKey),
                    )
                )
                invalid -> FooterText(stringResource(R.string.psst_lora_link_invalid))
            }
        }
    }
}

@Composable
fun LoRaPeersView(state: LoRaState, onBackClick: () -> Unit, modifier: Modifier = Modifier) {
    LoRaScaffold(title = stringResource(R.string.psst_lora_peers_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (state.peers.isEmpty()) item { FooterText(stringResource(R.string.psst_lora_peers_empty)) }
            items(state.peers, key = { it.card.nodeNum }) { p -> PeerRow(p) { state.eventSink(LoRaEvent.Unlink(p.card.nodeNum)) } }
        }
    }
}

@Composable
private fun PeerRow(p: LabPeer, onUnlink: () -> Unit) {
    ListItem(
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Key())),
        supportingContent = {
            Column {
                p.card.matrixUserId?.let { Text(it) }
                Text(stringResource(R.string.psst_lora_peer_line, MeshNode.userId(p.card.nodeNum), LabIdentity.fingerprint(p.card.publicKey)))
                Text(
                    "${stringResource(
                        if (p.source == LabPeer.SOURCE_MATRIX) R.string.psst_lora_peer_via_chat else R.string.psst_lora_peer_via_qr
                    )} · ${relativeTime(p.linkedAt)}",
                    color = ElementTheme.colors.textSecondary,
                )
            }
        },
        trailingContent = ListItemContent.Custom {
            io.element.android.libraries.designsystem.theme.components.TextButton(
                text = stringResource(R.string.psst_lora_action_unlink),
                onClick = onUnlink,
                destructive = true,
            )
        },
    ) { Text(p.card.name.ifEmpty { MeshNode.userId(p.card.nodeNum) }) }
}

@Composable
fun LoRaSecurityView(onBackClick: () -> Unit, modifier: Modifier = Modifier) {
    LoRaScaffold(title = stringResource(R.string.psst_lora_security_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.psst_lora_security_meshtastic_title), style = ElementTheme.typography.fontHeadingSmMedium)
            Text(stringResource(R.string.psst_lora_security_meshtastic_body), style = ElementTheme.typography.fontBodyMdRegular)
            Text(stringResource(R.string.psst_lora_security_psst_title), style = ElementTheme.typography.fontHeadingSmMedium)
            Text(stringResource(R.string.psst_lora_security_psst_body), style = ElementTheme.typography.fontBodyMdRegular)
        }
    }
}
