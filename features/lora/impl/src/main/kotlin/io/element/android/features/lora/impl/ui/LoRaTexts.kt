/*
 * PSST (D99): texts of the LoRa screens (client states, events, delivery states, encryption badge) and shared parts.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.lora.impl.R
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.psstmesh.ClientState
import io.element.android.libraries.psstmesh.Conversation
import io.element.android.libraries.psstmesh.DeliveryState
import io.element.android.libraries.psstmesh.FailReason
import io.element.android.libraries.psstmesh.MeshClientError
import io.element.android.libraries.psstmesh.MeshEvent
import io.element.android.libraries.psstmesh.MessageSecurity

@Composable
internal fun LoRaScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                titleStr = title,
                navigationIcon = { BackButton(onClick = onBackClick) },
            )
        },
        content = content,
    )
}

@Composable
internal fun clientStateText(state: ClientState): String = when (state) {
    ClientState.Ready -> stringResource(R.string.psst_lora_state_ready)
    ClientState.Configuring -> stringResource(R.string.psst_lora_state_configuring)
    ClientState.Connecting -> stringResource(R.string.psst_lora_state_connecting)
    is ClientState.Disconnected -> state.reason?.let { stringResource(R.string.psst_lora_state_disconnected_reason, it) }
        ?: stringResource(R.string.psst_lora_state_disconnected)
}

@Composable
internal fun eventText(e: MeshEvent): String = when (e) {
    is MeshEvent.ConfigLoaded -> stringResource(R.string.psst_lora_event_config, e.nodes, e.channels)
    is MeshEvent.RadioRejected -> stringResource(R.string.psst_lora_event_rejected, e.packetId.toString(), e.code)
    is MeshEvent.RadioNotification -> stringResource(R.string.psst_lora_event_notification, e.message)
    MeshEvent.RadioRebooted -> stringResource(R.string.psst_lora_event_rebooted)
    is MeshEvent.EncryptedPart -> stringResource(R.string.psst_lora_event_part, e.received, e.of, e.peerName)
    is MeshEvent.FrameFromUnlinkedNode -> stringResource(R.string.psst_lora_event_unlinked, io.element.android.libraries.psstmesh.MeshNode.userId(e.node))
    is MeshEvent.ReplayRejected -> stringResource(R.string.psst_lora_event_replay, e.peerName)
    is MeshEvent.VerificationFailed -> stringResource(R.string.psst_lora_event_verify_failed, e.peerName)
}

@Composable
internal fun conversationTitle(state: LoRaState, c: Conversation): String = when (c) {
    is Conversation.Channel -> state.channel(c.index)?.name?.ifEmpty { null }
        ?: if (c.index == 0) stringResource(R.string.psst_lora_public_channel) else stringResource(R.string.psst_lora_channel_n, c.index)
    is Conversation.Direct -> state.nodeTitle(c.node)
}

@Composable
internal fun sendErrorText(e: Throwable): String = when (e) {
    MeshClientError.NotReady -> stringResource(R.string.psst_lora_error_not_ready)
    is MeshClientError.TextTooLong -> stringResource(R.string.psst_lora_error_too_long, e.maxBytes)
    MeshClientError.UnknownPeer -> stringResource(R.string.psst_lora_error_unknown_peer)
    MeshClientError.Empty -> stringResource(R.string.psst_lora_error_empty)
    else -> e.message ?: e.toString()
}

@Composable
internal fun failReasonText(r: FailReason): String = when (r) {
    is FailReason.AckTimeout -> stringResource(R.string.psst_lora_fail_ack_timeout, r.seconds)
    FailReason.ConnectionLost -> stringResource(R.string.psst_lora_fail_connection_lost)
    FailReason.NotSent -> stringResource(R.string.psst_lora_fail_not_sent)
    is FailReason.Routing -> when (r.error) {
        "MAX_RETRANSMIT" -> stringResource(R.string.psst_lora_fail_max_retransmit)
        "NO_ROUTE" -> stringResource(R.string.psst_lora_fail_no_route)
        "GOT_NAK" -> stringResource(R.string.psst_lora_fail_got_nak)
        "TIMEOUT" -> stringResource(R.string.psst_lora_fail_timeout)
        "NO_INTERFACE" -> stringResource(R.string.psst_lora_fail_no_interface)
        "NO_CHANNEL" -> stringResource(R.string.psst_lora_fail_no_channel)
        "TOO_LARGE" -> stringResource(R.string.psst_lora_fail_too_large)
        "NO_RESPONSE" -> stringResource(R.string.psst_lora_fail_no_response)
        "DUTY_CYCLE_LIMIT" -> stringResource(R.string.psst_lora_fail_duty_cycle)
        "PKI_FAILED", "PKI_SEND_FAIL_PUBLIC_KEY" -> stringResource(R.string.psst_lora_fail_pki)
        "PKI_UNKNOWN_PUBKEY" -> stringResource(R.string.psst_lora_fail_pki_unknown)
        "NOT_AUTHORIZED" -> stringResource(R.string.psst_lora_fail_not_authorized)
        "RATE_LIMIT_EXCEEDED" -> stringResource(R.string.psst_lora_fail_rate_limit)
        else -> stringResource(R.string.psst_lora_fail_other, r.error)
    }
}

@Composable
internal fun hopsText(h: Int): String = if (h == 0) stringResource(R.string.psst_lora_hops_direct) else pluralStringResource(R.plurals.psst_lora_hops, h, h)

@Composable
internal fun securityTitle(s: MessageSecurity): String = when (s) {
    MessageSecurity.PsstE2E -> stringResource(R.string.psst_lora_badge_psst)
    MessageSecurity.MeshtasticPki -> stringResource(R.string.psst_lora_badge_pki)
    MessageSecurity.MeshtasticChannel -> stringResource(R.string.psst_lora_badge_channel)
    MessageSecurity.MeshtasticDefaultKey -> stringResource(R.string.psst_lora_badge_default_key)
    MessageSecurity.None -> stringResource(R.string.psst_lora_badge_none)
}

@Composable
internal fun securityColor(s: MessageSecurity): Color = when (s) {
    MessageSecurity.PsstE2E -> ElementTheme.colors.textSuccessPrimary
    MessageSecurity.MeshtasticPki, MessageSecurity.MeshtasticChannel -> ElementTheme.colors.iconInfoPrimary
    MessageSecurity.MeshtasticDefaultKey, MessageSecurity.None -> ElementTheme.colors.textCriticalPrimary
}

/** Who protects the content on the air: psst encryption / Meshtastic only / public channel key. */
@Composable
internal fun SecurityBadge(security: MessageSecurity, modifier: Modifier = Modifier) {
    val title = securityTitle(security)
    val a11y = stringResource(R.string.psst_lora_badge_a11y, title)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = a11y },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = when (security) {
                MessageSecurity.PsstE2E -> CompoundIcons.LockSolid()
                MessageSecurity.MeshtasticPki, MessageSecurity.MeshtasticChannel -> CompoundIcons.Lock()
                MessageSecurity.MeshtasticDefaultKey, MessageSecurity.None -> CompoundIcons.LockOff()
            },
            contentDescription = null,
            tint = securityColor(security),
            modifier = Modifier.size(14.dp),
        )
        Text(title, style = ElementTheme.typography.fontBodyXsMedium, color = securityColor(security))
    }
}

@Composable
internal fun DeliveryLabel(state: DeliveryState, chunks: Int, acked: Int, modifier: Modifier = Modifier) {
    val (text, color) = when (state) {
        DeliveryState.Queued -> stringResource(R.string.psst_lora_delivery_queued) to ElementTheme.colors.textSecondary
        DeliveryState.Sent -> (
            if (chunks > 1) stringResource(R.string.psst_lora_delivery_sent_parts, acked, chunks) else stringResource(R.string.psst_lora_delivery_sent)
            ) to ElementTheme.colors.textSecondary
        DeliveryState.Delivered -> stringResource(R.string.psst_lora_delivery_delivered) to ElementTheme.colors.textSuccessPrimary
        is DeliveryState.Failed -> stringResource(R.string.psst_lora_delivery_failed, failReasonText(state.reason)) to ElementTheme.colors.textCriticalPrimary
    }
    Text(text, modifier = modifier.padding(start = 2.dp), style = ElementTheme.typography.fontBodyXsRegular, color = color)
}
