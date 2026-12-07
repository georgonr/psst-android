/*
 * PSST (R-2701-UX, A1 / A2 / A4): navigation to the walkie-talkie from any screen of the session (collected by the
 * logged-in flow) and the „Vysielačka“ tab of the home screen: my walkie-talkies with who is connected and who speaks,
 * invites with Accept / Decline, and the empty state with „+ Nová vysielačka“ and „Viac v pomocníkovi“.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.psstptt.api.PsstWalkieItem
import io.element.android.features.psstptt.api.PsstWalkieRequest
import io.element.android.features.psstptt.api.PsstWalkieService
import io.element.android.features.psstptt.api.PsstWalkieUi
import io.element.android.features.psstptt.api.R
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.HorizontalDivider
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.psstl2a.PsstHelp
import io.element.android.libraries.psstptt.PsstWalkieStatus
import io.element.android.libraries.androidutils.system.openUrlInExternalApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstWalkieUi(
    @ApplicationContext private val context: Context,
    private val service: PsstWalkieService,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
) : PsstWalkieUi {
    private val _requests = MutableSharedFlow<PsstWalkieRequest>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val requests: Flow<PsstWalkieRequest> = _requests

    override fun open(roomId: RoomId) {
        _requests.tryEmit(PsstWalkieRequest.Open(roomId))
    }

    override fun create() {
        _requests.tryEmit(PsstWalkieRequest.Create)
    }

    override fun openDirect(userId: UserId) {
        sessionScope.launch {
            service.openOrCreateDirect(userId)
                .onSuccess(::open)
                .onFailure { Toast.makeText(context, R.string.psst_walkie_create_failed, Toast.LENGTH_LONG).show() }
        }
    }

    @Composable
    override fun HomeTab(contentPadding: PaddingValues, modifier: Modifier) {
        val items by remember { service.items }.collectAsState(initial = null)
        val scope = rememberCoroutineScope()
        WalkieListView(
            items = items,
            onOpen = ::open,
            onCreate = ::create,
            onAccept = { roomId -> scope.launch { service.acceptInvite(roomId).onSuccess { open(roomId) } } },
            onDecline = { roomId -> scope.launch { service.declineInvite(roomId) } },
            contentPadding = contentPadding,
            modifier = modifier,
        )
    }
}

/** The walkie-talkie icon (Material settings_input_antenna). */
@Composable
fun walkieIcon(): ImageVector = ImageVector.vectorResource(R.drawable.ic_psst_walkie)

@Composable
internal fun WalkieListView(
    items: List<PsstWalkieItem>?,
    onOpen: (RoomId) -> Unit,
    onCreate: () -> Unit,
    onAccept: (RoomId) -> Unit,
    onDecline: (RoomId) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    if (items != null && items.isEmpty()) {
        WalkieEmptyState(onCreate = onCreate, modifier = modifier.padding(contentPadding))
        return
    }
    LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = contentPadding) {
        items(items.orEmpty(), key = { it.roomId.value }) { item ->
            WalkieRow(item = item, onOpen = onOpen, onAccept = onAccept, onDecline = onDecline)
            HorizontalDivider()
        }
    }
}

@Composable
internal fun WalkieEmptyState(onCreate: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = walkieIcon(),
            contentDescription = null,
            tint = ElementTheme.colors.iconSecondary,
            modifier = Modifier.size(56.dp),
        )
        Text(
            text = stringResource(R.string.psst_walkie_tab),
            style = ElementTheme.typography.fontHeadingSmMedium,
            color = ElementTheme.colors.textPrimary,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = stringResource(R.string.psst_walkie_empty),
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        Button(
            text = stringResource(R.string.psst_walkie_new),
            onClick = onCreate,
            modifier = Modifier.padding(top = 24.dp),
        )
        PsstHelpLink(slug = "walkie-talkie", modifier = Modifier.padding(top = 8.dp))
    }
}

/** „Viac v pomocníkovi“: the topic page on psst.pro/docs in the system browser. */
@Composable
fun PsstHelpLink(slug: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    TextButton(
        text = stringResource(R.string.psst_walkie_more_help),
        size = ButtonSize.Small,
        onClick = { context.openUrlInExternalApp(PsstHelp.topicUrl(context.resources.configuration.locales[0].language, slug)) },
        modifier = modifier,
    )
}

@Composable
private fun WalkieRow(
    item: PsstWalkieItem,
    onOpen: (RoomId) -> Unit,
    onAccept: (RoomId) -> Unit,
    onDecline: (RoomId) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !item.isInvite) { onOpen(item.roomId) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box {
            Avatar(
                avatarData = AvatarData(item.roomId.value, item.name, item.avatarUrl, AvatarSize.RoomListItem),
                avatarType = AvatarType.Room(),
            )
            if (item.iAmConnected) {
                // The dot: this device is connected.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(14.dp)
                        .background(ElementTheme.colors.bgCanvasDefault, CircleShape)
                        .padding(2.dp)
                        .background(ElementTheme.colors.iconSuccessPrimary, CircleShape)
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = ElementTheme.typography.fontBodyLgMedium,
                color = ElementTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val (subtitle, highlighted) = rowSubtitle(item)
            Text(
                text = subtitle,
                style = if (highlighted) ElementTheme.typography.fontBodyMdMedium else ElementTheme.typography.fontBodyMdRegular,
                color = if (highlighted) ElementTheme.colors.textActionAccent else ElementTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.isInvite) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(text = stringResource(R.string.psst_walkie_decline), size = ButtonSize.Small, onClick = { onDecline(item.roomId) })
                    Button(text = stringResource(R.string.psst_walkie_accept), size = ButtonSize.Small, onClick = { onAccept(item.roomId) })
                }
            }
        }
        if (!item.isInvite && item.status == PsstWalkieStatus.Unknown && !item.iAmConnected) {
            Text(
                text = stringResource(R.string.psst_walkie_connect),
                style = ElementTheme.typography.fontBodyMdMedium,
                color = ElementTheme.colors.textActionAccent,
            )
        }
    }
}

@Composable
private fun rowSubtitle(item: PsstWalkieItem): Pair<String, Boolean> = when {
    item.isInvite -> stringResource(R.string.psst_walkie_invite) to false
    item.needsSetup -> stringResource(R.string.psst_walkie_setting_up) to false
    else -> when (val status = item.status) {
        is PsstWalkieStatus.Speaking -> stringResource(R.string.psst_walkie_talking, status.name) to true
        is PsstWalkieStatus.Connected -> stringResource(R.string.psst_walkie_connected_names, status.names.joinToString(", ")) to false
        PsstWalkieStatus.Nobody -> stringResource(R.string.psst_walkie_nobody) to false
        PsstWalkieStatus.Unknown -> stringResource(R.string.psst_walkie_not_connected) to false
    }
}
