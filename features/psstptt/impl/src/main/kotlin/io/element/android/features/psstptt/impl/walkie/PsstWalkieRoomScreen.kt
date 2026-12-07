/*
 * PSST (R-2701-UX, A3): the walkie room screen — room switcher and „Rozhovor“ on top, the state line („Voľné“,
 * „Hovorí X“, „Vysielaš“, „Nepripojené“ + „Pripojiť“), the big round „Drž a hovor“ button (press and hold), the
 * connected people (the speaker highlighted), „Odpojiť“, and for admins a link to the settings. Opening the screen
 * finishes the set up of a walkie room whose step 2 failed (A0.3). The foreground service and its notification stay as
 * in R-2701 F.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.AppScope
import io.element.android.annotations.ContributesNode
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstptt.api.PsstPttConnectError
import io.element.android.features.psstptt.api.PsstPttConnectException
import io.element.android.features.psstptt.api.PsstPttService
import io.element.android.features.psstptt.api.PsstPttSessionManager
import io.element.android.features.psstptt.api.PsstPttSessionState
import io.element.android.features.psstptt.api.PsstPttSessionState.Connection
import io.element.android.features.psstptt.api.PsstPttSessionState.Floor
import io.element.android.features.psstptt.api.PsstWalkieEntryPoint
import io.element.android.features.psstptt.api.PsstWalkieItem
import io.element.android.features.psstptt.api.PsstWalkiePerson
import io.element.android.features.psstptt.api.PsstWalkieRoomInfo
import io.element.android.features.psstptt.api.PsstWalkieService
import io.element.android.features.psstptt.api.R
import io.element.android.features.psstptt.impl.messageRes
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.createNode
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.DropdownMenu
import io.element.android.libraries.designsystem.theme.components.DropdownMenuItem
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.launch

@ContributesBinding(AppScope::class)
class DefaultPsstWalkieEntryPoint : PsstWalkieEntryPoint {
    override fun createRoomNode(parentNode: Node, buildContext: BuildContext, roomId: RoomId, callback: PsstWalkieEntryPoint.Callback): Node =
        parentNode.createNode<PsstWalkieRoomNode>(buildContext, listOf(PsstWalkieRoomNode.Inputs(roomId), callback))

    override fun createCreateNode(parentNode: Node, buildContext: BuildContext, callback: PsstWalkieEntryPoint.Callback): Node =
        parentNode.createNode<PsstWalkieCreateNode>(buildContext, listOf(callback))
}

@ContributesNode(SessionScope::class)
@AssistedInject
class PsstWalkieRoomNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val service: PsstWalkieService,
    private val pttService: PsstPttService,
    private val sessionManager: PsstPttSessionManager,
) : Node(buildContext, plugins = plugins) {
    data class Inputs(val roomId: RoomId) : NodeInputs

    private val roomId = inputs<Inputs>().roomId
    private val callback: PsstWalkieEntryPoint.Callback = callback()

    @Composable
    override fun View(modifier: Modifier) {
        val info by remember { service.roomInfo(roomId) }.collectAsState(initial = null)
        val items by remember { service.items }.collectAsState(initial = emptyList())
        val session by sessionManager.state.collectAsState()
        LaunchedEffect(Unit) { service.finishSetupIfNeeded(roomId) }
        PsstWalkieRoomView(
            roomId = roomId,
            info = info,
            items = items,
            session = session?.takeIf { it.parentRoomId == roomId },
            connect = { name -> pttService.connect(roomId, name) },
            onPress = sessionManager::press,
            onRelease = sessionManager::release,
            onDisconnect = sessionManager::disconnect,
            onDismissSendFailure = sessionManager::dismissSendFailure,
            onSwitch = { callback.openWalkie(it, replaceCurrent = true) },
            onChat = { callback.openChat(roomId) },
            onSettings = { callback.openSettings(roomId) },
            onBack = { callback.close() },
            modifier = modifier,
        )
    }
}

@Composable
internal fun PsstWalkieRoomView(
    roomId: RoomId,
    info: PsstWalkieRoomInfo?,
    items: List<PsstWalkieItem>,
    session: PsstPttSessionState?,
    connect: suspend (String) -> Result<Unit>,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    onDisconnect: () -> Unit,
    onDismissSendFailure: () -> Unit,
    onSwitch: (RoomId) -> Unit,
    onChat: () -> Unit,
    onSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<Int?>(null) }
    var switcherOpen by remember { mutableStateOf(false) }
    val name = info?.name.orEmpty()

    fun doConnect() {
        scope.launch {
            connect(name).onFailure {
                error = when ((it as? PsstPttConnectException)?.error) {
                    PsstPttConnectError.NO_MICROPHONE_PERMISSION -> R.string.psst_ptt_mic_needed
                    PsstPttConnectError.IN_CALL -> R.string.psst_ptt_in_call
                    else -> R.string.psst_ptt_failed
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) doConnect() else error = R.string.psst_ptt_mic_needed
    }

    fun onConnectClick() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            doConnect()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(onClick = onBack) },
                title = {
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clickable { switcherOpen = true }
                                .semantics { contentDescription = name },
                        ) {
                            Avatar(
                                avatarData = AvatarData(roomId.value, name, info?.avatarUrl, AvatarSize.CurrentRoomTopBar),
                                avatarType = AvatarType.Room(),
                            )
                            Text(
                                text = "$name ▾",
                                style = ElementTheme.typography.fontBodyLgMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                        }
                        DropdownMenu(expanded = switcherOpen, onDismissRequest = { switcherOpen = false }) {
                            items.filter { !it.isInvite }.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = {
                                        switcherOpen = false
                                        if (item.roomId != roomId) onSwitch(item.roomId)
                                    },
                                    leadingIcon = {
                                        Avatar(
                                            avatarData = AvatarData(item.roomId.value, item.name, item.avatarUrl, AvatarSize.CurrentRoomTopBar),
                                            avatarType = AvatarType.Room(),
                                        )
                                    },
                                )
                            }
                        }
                    }
                },
                actions = {
                    TextButton(text = stringResource(R.string.psst_walkie_chat), leadingIcon = null, onClick = onChat)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StateLine(info = info, session = session)
            Spacer(Modifier.height(16.dp))
            if (session == null) {
                Button(
                    text = stringResource(R.string.psst_walkie_connect),
                    enabled = info?.isEnabled == true,
                    onClick = ::onConnectClick,
                )
            }
            Spacer(Modifier.height(24.dp))
            TalkButton(session = session, onPress = onPress, onRelease = onRelease)
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.psst_walkie_people_connected),
                style = ElementTheme.typography.fontBodySmMedium,
                color = ElementTheme.colors.textSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
            PeopleList(info = info, modifier = Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (info?.isAdmin == true) {
                    TextButton(text = stringResource(R.string.psst_walkie_settings), size = ButtonSize.Medium, onClick = onSettings)
                } else {
                    Spacer(Modifier.size(1.dp))
                }
                if (session != null) {
                    OutlinedButton(
                        text = stringResource(R.string.psst_walkie_disconnect),
                        destructive = true,
                        onClick = onDisconnect,
                    )
                }
            }
        }
    }
    error?.let { message -> ErrorDialog(content = stringResource(message), onSubmit = { error = null }) }
    // PSST (R-2701-UX QA, Q4): a take that could not be sent is never silent.
    session?.sendFailure?.let { failure -> ErrorDialog(content = stringResource(failure.messageRes()), onSubmit = onDismissSendFailure) }
}

@Composable
private fun StateLine(info: PsstWalkieRoomInfo?, session: PsstPttSessionState?) {
    val (text, color) = when {
        info != null && !info.isEnabled && info.needsSetup -> stringResource(R.string.psst_walkie_setting_up) to ElementTheme.colors.textSecondary
        session == null -> stringResource(R.string.psst_walkie_not_connected) to ElementTheme.colors.textSecondary
        session.connection == Connection.JOINING -> stringResource(R.string.psst_ptt_joining) to ElementTheme.colors.textSecondary
        session.connection == Connection.CONNECTING -> stringResource(R.string.psst_ptt_connecting) to ElementTheme.colors.textSecondary
        session.connection == Connection.FAILED -> stringResource(R.string.psst_ptt_failed) to ElementTheme.colors.textCriticalPrimary
        else -> when (val floor = session.floor) {
            is Floor.Transmitting -> stringResource(R.string.psst_walkie_you_talking) to ElementTheme.colors.textCriticalPrimary
            is Floor.Receiving -> stringResource(R.string.psst_walkie_talking, floor.name) to ElementTheme.colors.textActionAccent
            is Floor.Busy -> stringResource(R.string.psst_walkie_talking, floor.name) to ElementTheme.colors.textActionAccent
            Floor.Idle -> (info?.speaker?.let { stringResource(R.string.psst_walkie_talking, it) } ?: stringResource(R.string.psst_walkie_free)) to
                if (info?.speaker != null) ElementTheme.colors.textActionAccent else ElementTheme.colors.textPrimary
        }
    }
    Text(
        text = text,
        style = ElementTheme.typography.fontHeadingMdBold,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
    )
}

/** Press and hold: down takes the floor (or plays busy), up releases it. */
@Composable
private fun TalkButton(session: PsstPttSessionState?, onPress: () -> Unit, onRelease: () -> Unit) {
    val enabled = session?.connection == Connection.CONNECTED
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val label = stringResource(R.string.psst_walkie_hold)
    val background: Color = when {
        !enabled -> ElementTheme.colors.bgActionPrimaryDisabled
        session?.isTransmitting == true -> ElementTheme.colors.bgCriticalPrimary
        else -> ElementTheme.colors.bgActionPrimaryRest
    }
    Box(
        modifier = Modifier
            .size(200.dp)
            .background(background, CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        press()
                        try {
                            tryAwaitRelease()
                        } finally {
                            release()
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(imageVector = CompoundIcons.MicOn(), contentDescription = null, tint = ElementTheme.colors.iconOnSolidPrimary, modifier = Modifier.size(48.dp))
            Text(
                text = label,
                style = ElementTheme.typography.fontBodyLgMedium,
                color = ElementTheme.colors.textOnSolidPrimary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun PeopleList(info: PsstWalkieRoomInfo?, modifier: Modifier = Modifier) {
    when {
        info == null -> Spacer(modifier)
        !info.hasJoinedPttRoom -> Text(
            text = stringResource(R.string.psst_walkie_tap_connect),
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textSecondary,
            modifier = modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
        info.connected.isEmpty() -> Text(
            text = stringResource(R.string.psst_walkie_nobody),
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textSecondary,
            modifier = modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
        else -> LazyColumn(modifier = modifier.fillMaxWidth()) {
            items(info.connected, key = { it.userId.value }) { person -> PersonRow(person) }
        }
    }
}

@Composable
private fun PersonRow(person: PsstWalkiePerson) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(
            avatarData = AvatarData(person.userId.value, person.name, person.avatarUrl, AvatarSize.UserListItem),
            avatarType = AvatarType.User,
        )
        Text(
            text = person.name,
            style = if (person.isSpeaking) ElementTheme.typography.fontBodyLgMedium else ElementTheme.typography.fontBodyLgRegular,
            color = if (person.isSpeaking) ElementTheme.colors.textActionAccent else ElementTheme.colors.textPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (person.isSpeaking) {
            Icon(imageVector = CompoundIcons.MicOn(), contentDescription = null, tint = ElementTheme.colors.iconAccentPrimary)
        }
    }
}
