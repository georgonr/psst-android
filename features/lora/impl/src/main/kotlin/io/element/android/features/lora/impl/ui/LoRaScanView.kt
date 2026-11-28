/*
 * PSST (D99): radio scan. The Bluetooth permissions are requested here, i.e. only when the user opened LoRa and chose
 * to search for radios (API 31+: BLUETOOTH_SCAN "neverForLocation" + BLUETOOTH_CONNECT; API ≤ 30: the system needs
 * ACCESS_FINE_LOCATION for BLE scan results). The list keeps first-seen order and is throttled (ScanList).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.impl.R
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.psstmesh.DiscoveredRadio

/** Permissions LoRa needs for a scan on this Android version. */
internal fun loraScanPermissions(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
} else {
    listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun LoRaScanView(
    state: LoRaState,
    onBackClick: () -> Unit,
    onRadioSelected: (DiscoveredRadio) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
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
    LoRaScaffold(title = stringResource(R.string.psst_lora_scan_title), onBackClick = onBackClick, modifier = modifier) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (!permissions.allPermissionsGranted) {
                item {
                    PreferenceCategory(showTopDivider = false) {
                        FooterText(
                            stringResource(
                                if (Build.VERSION.SDK_INT >=
                                    Build.VERSION_CODES.S) {
                                        R.string.psst_lora_scan_permission
                                    } else {
                                        R.string.psst_lora_scan_permission_legacy
                                    }
                            )
                        )
                        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Button(text = stringResource(R.string.psst_lora_action_allow), onClick = { permissions.launchMultiplePermissionRequest() })
                            TextButton(
                                text = stringResource(R.string.psst_lora_action_open_settings),
                                onClick = {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                },
                            )
                        }
                    }
                }
            } else {
                state.bluetoothProblem?.let { item { FooterText(stringResource(R.string.psst_lora_bt_off)) } }
                if (state.radios.isEmpty()) {
                    item {
                        ListItem(leadingContent = ListItemContent.Custom { CircularProgressIndicator(modifier = Modifier.size(20.dp)) }) {
                            Text(stringResource(R.string.psst_lora_scan_searching))
                        }
                    }
                }
                // first-seen order: rows never move under the finger
                items(state.radios, key = { it.id }) { r ->
                    ListItem(
                        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Host())),
                        trailingContent = ListItemContent.Text(stringResource(R.string.psst_lora_dbm, r.rssi)),
                        supportingContent = { Text(r.id) },
                        onClick = { onRadioSelected(r) },
                    ) { Text(r.name, modifier = Modifier.padding(end = 4.dp)) }
                }
            }
            item { FooterText(stringResource(R.string.psst_lora_scan_footer)) }
        }
    }
}
