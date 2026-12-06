/*
 * PSST (R-2612, L2-02 … L2-08): the psst parts of a messages screen — channel / discussion banner, comments button
 * under channel posts, topic tabs, the checklist composer and checklist ticks.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.rooms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.ContributesBinding
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstl2a.api.LocalPsstTimelineExtras
import io.element.android.features.psstl2a.api.PsstMessagesCallbacks
import io.element.android.features.psstl2a.api.PsstMessagesExtension
import io.element.android.features.psstl2a.api.PsstTimelineExtras
import io.element.android.features.psstl2a.api.R
import io.element.android.features.psstl2a.impl.PsstChip
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.components.dialogs.TextFieldDialog
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.DropdownMenu
import io.element.android.libraries.designsystem.theme.components.DropdownMenuItem
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Surface
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.MessageEventType
import io.element.android.libraries.matrix.api.room.StateEventType
import io.element.android.libraries.matrix.api.room.powerlevels.permissionsAsState
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstChannelMerge
import io.element.android.libraries.psstl2a.PsstChecklist
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import io.element.android.libraries.psstl2a.PsstTopic
import io.element.android.libraries.psstl2a.PsstTopicTab
import io.element.android.libraries.psstl2a.PsstTopicTabs
import io.element.android.services.toolbox.api.strings.StringProvider
import kotlinx.coroutines.launch

@ContributesBinding(RoomScope::class)
class DefaultPsstMessagesExtension(
    private val room: JoinedRoom,
    private val matrixClient: MatrixClient,
    private val service: PsstL2aMatrixService,
    private val topicsStore: PrefsPsstTopicsStore,
    private val stringProvider: StringProvider,
) : PsstMessagesExtension {
    @Composable
    override fun Provide(threadRootEventId: EventId?, callbacks: PsstMessagesCallbacks, content: @Composable () -> Unit) {
        val scope = rememberCoroutineScope()
        val model = remember {
            PsstRoomScreenModel(
                scope = scope,
                backend = SdkPsstRoomBackend(room, matrixClient, service),
                topicsStore = topicsStore,
                anchorBody = { name, excerpt, link -> stringProvider.getString(R.string.psst_channel_anchor_body, name, excerpt, link) },
            )
        }
        LaunchedEffect(Unit) { model.start() }
        val extras = remember(threadRootEventId, callbacks) {
            RoomExtras(model, room, service, matrixClient.sessionId.value, threadRootEventId, callbacks)
        }
        CompositionLocalProvider(LocalPsstTimelineExtras provides extras) {
            content()
        }
    }
}

@Stable
private class RoomExtras(
    private val model: PsstRoomScreenModel,
    private val room: JoinedRoom,
    private val service: PsstL2aMatrixService,
    override val ownUserId: String,
    private val threadRoot: EventId?,
    private val callbacks: PsstMessagesCallbacks,
) : PsstTimelineExtras {
    private var showChecklistComposer by mutableStateOf(false)
    private var error by mutableStateOf<Int?>(null)

    override fun toggleChecklistReaction(eventId: EventId, key: String) = callbacks.toggleReaction(eventId, key)

    @Composable
    override fun AttachmentMenuItems(dismiss: () -> Unit) {
        ListItem(
            modifier = Modifier.clickable {
                dismiss()
                showChecklistComposer = true
            },
            leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.ListBulleted())),
            content = { Text(stringResource(R.string.psst_checklist)) },
        )
    }

    @Composable
    override fun Header(modifier: Modifier) {
        val scope = rememberCoroutineScope()
        val kind by model.kind.collectAsState()
        val info by room.roomInfoFlow.collectAsState()
        val canPost by room.permissionsAsState(false) { it.canOwnUserSendMessage(MessageEventType.RoomMessage) }
        if (threadRoot == null) {
            when (val k = kind) {
                is PsstRoomKind.Channel -> Banner(
                    text = stringResource(R.string.psst_channel_banner_title) + " · " + stringResource(
                        if (canPost) R.string.psst_channel_banner_admin else R.string.psst_channel_banner_member,
                        info.joinedMembersCount.toInt(),
                    ),
                    action = k.state.discussionRoomID?.let { id ->
                        stringResource(R.string.psst_channel_banner_discussion) to { callbacks.openRoom(RoomId(id), null, k.state.via) }
                    },
                    modifier = modifier,
                )
                is PsstRoomKind.Discussion -> Banner(
                    text = stringResource(R.string.psst_discussion_banner),
                    action = stringResource(R.string.psst_discussion_banner_open) to {
                        callbacks.openRoom(RoomId(k.state.channelRoomID), null, k.state.via)
                    },
                    modifier = modifier,
                )
                is PsstRoomKind.Group -> if (k.topics.enabled) TopicTabs(modifier)
                PsstRoomKind.Plain -> Unit
            }
        }
        if (showChecklistComposer) {
            PsstChecklistComposerDialog(
                onDismiss = { showChecklistComposer = false },
                onCreate = { checklist ->
                    showChecklistComposer = false
                    scope.launch {
                        val content = checklist.contentJsonObject.inThread(threadRoot?.value)
                        service.sendMessage(room.roomId, PsstJson.string(content)).onFailure { error = R.string.psst_checklist_send_failed }
                    }
                },
            )
        }
        error?.let { ErrorDialog(content = stringResource(it), onSubmit = { error = null }) }
    }

    @Composable
    private fun Banner(text: String, action: Pair<String, () -> Unit>?, modifier: Modifier) {
        Surface(modifier = modifier.fillMaxWidth(), color = ElementTheme.colors.bgSubtleSecondary) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    text = text,
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = ElementTheme.colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (action != null) TextButton(text = action.first, onClick = action.second)
            }
        }
    }

    @Composable
    private fun TopicTabs(modifier: Modifier) {
        val scope = rememberCoroutineScope()
        val topics by model.topics.collectAsState()
        val canManage by room.permissionsAsState(false) { it.canOwnUserSendState(StateEventType.Custom(PsstRoomsEventType.TOPICS)) }
        var showClosed by remember { mutableStateOf(false) }
        var creating by remember { mutableStateOf(false) }
        var renaming by remember { mutableStateOf<PsstTopic?>(null) }
        var menuFor by remember { mutableStateOf<String?>(null) }
        fun run(block: suspend () -> Result<*>) {
            scope.launch { block().onFailure { error = R.string.psst_topics_failed } }
        }
        Row(
            modifier = modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // PSST (R-2701): "Všetky / All" first — the whole group timeline across topics, selected here (as iOS).
            for (tab in PsstTopicTabs.tabs(topics, showClosed)) when (tab) {
                PsstTopicTab.All -> PsstChip(
                    text = "# " + stringResource(R.string.psst_topics_all),
                    selected = PsstTopicTabs.isSelected(tab, threadRoot?.value),
                    onClick = {},
                )
                is PsstTopicTab.Topic -> {
                    val topic = tab.topic
                    Box {
                        PsstChip(
                            text = (if (topic.isClosed) "🔒 " else "") + topic.title + if (topic.replyCount > 0) " · ${topic.replyCount}" else "",
                            selected = false,
                            dimmed = topic.isClosed,
                            onClick = { callbacks.openThread(EventId(topic.rootEventID)) },
                            onLongClick = { menuFor = topic.rootEventID },
                        )
                        DropdownMenu(expanded = menuFor == topic.rootEventID, onDismissRequest = { menuFor = null }) {
                            if (model.canRename(topic)) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.psst_topics_rename)) }, onClick = {
                                    menuFor = null
                                    renaming = topic
                                })
                            }
                            if (model.canToggleClosed(topic, canManage)) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (topic.isClosed) R.string.psst_topics_reopen else R.string.psst_topics_close)) },
                                    onClick = {
                                        menuFor = null
                                        run { model.setClosed(topic, !topic.isClosed, canManage) }
                                    },
                                )
                            }
                        }
                    }
                }
                is PsstTopicTab.ClosedToggle -> PsstChip(
                    text = if (tab.showingClosed) stringResource(R.string.psst_topics_hide_closed) else stringResource(R.string.psst_topics_show_closed, tab.closedCount),
                    selected = false,
                    dimmed = true,
                    onClick = { showClosed = !showClosed },
                )
                PsstTopicTab.New -> PsstChip(text = "+ " + stringResource(R.string.psst_topics_new), selected = false, onClick = { creating = true })
            }
        }
        if (creating) {
            TextFieldDialog(
                title = stringResource(R.string.psst_topics_new),
                value = "",
                placeholder = stringResource(R.string.psst_topics_editor_placeholder),
                content = stringResource(R.string.psst_topics_editor_create_footer),
                submitText = stringResource(R.string.psst_topics_editor_create),
                validation = { !it.isNullOrBlank() },
                onSubmit = { title ->
                    creating = false
                    scope.launch {
                        model.createTopic(title)
                            .onSuccess { callbacks.openThread(it) }
                            .onFailure { error = R.string.psst_topics_failed }
                    }
                },
                onDismissRequest = { creating = false },
            )
        }
        renaming?.let { topic ->
            TextFieldDialog(
                title = stringResource(R.string.psst_topics_rename),
                value = topic.title,
                placeholder = stringResource(R.string.psst_topics_editor_placeholder),
                content = stringResource(R.string.psst_topics_editor_rename_footer),
                validation = { !it.isNullOrBlank() },
                onSubmit = { title ->
                    renaming = null
                    run { model.renameTopic(topic, title) }
                },
                onDismissRequest = { renaming = null },
            )
        }
    }

    @Composable
    override fun BelowEvent(eventId: EventId?, body: String?) {
        if (threadRoot != null || eventId == null || body == null) return
        val kind by model.kind.collectAsState()
        if (kind !is PsstRoomKind.Channel || (kind as PsstRoomKind.Channel).state.discussionRoomID == null) return
        val summaries by model.summaries.collectAsState()
        val summary = summaries[eventId.value]
        val scope = rememberCoroutineScope()
        val info by room.roomInfoFlow.collectAsState()
        var isWorking by remember { mutableStateOf(false) }
        val reactions = PsstChannelMerge.sortedReactions(summary?.reactions.orEmpty()).take(3).joinToString(" ") { "${it.key} ${it.count}" }
        val label = if ((summary?.commentCount ?: 0) == 0) {
            stringResource(R.string.psst_channel_comments_none)
        } else {
            stringResource(R.string.psst_channel_comments_count, summary?.commentCount ?: 0)
        }
        Column(modifier = Modifier.padding(start = 16.dp, top = 2.dp)) {
            PsstChip(
                text = "💬 $label" + if (reactions.isNotEmpty()) "  $reactions" else "",
                selected = false,
                onClick = {
                    if (isWorking) return@PsstChip
                    isWorking = true
                    scope.launch {
                        val target = model.anchorFor(eventId.value, body, info.name ?: room.roomId.value)
                        isWorking = false
                        val channel = model.kind.value as? PsstRoomKind.Channel
                        if (target != null) {
                            callbacks.openRoom(target.first, target.second, channel?.state?.via.orEmpty())
                        } else {
                            error = R.string.psst_channel_comment_failed
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun PsstChecklistComposerDialog(onDismiss: () -> Unit, onCreate: (PsstChecklist) -> Unit) {
    var title by remember { mutableStateOf("") }
    var items by remember { mutableStateOf(listOf("", "")) }
    var allowOthers by remember { mutableStateOf(true) }
    val checklist = PsstChecklist.make(title, items, allowOthers)
    io.element.android.features.psstl2a.impl.PsstFullScreenDialog(
        title = stringResource(R.string.psst_checklist_new),
        dismissText = stringResource(io.element.android.libraries.ui.strings.CommonStrings.action_cancel),
        onDismiss = onDismiss,
        confirmText = stringResource(R.string.psst_checklist_create),
        confirmEnabled = checklist != null,
        onConfirm = { checklist?.let(onCreate) },
    ) {
        io.element.android.features.psstl2a.impl.PsstSectionHeader(stringResource(R.string.psst_checklist_title_header))
        io.element.android.libraries.designsystem.theme.components.TextField(
            value = title,
            onValueChange = { title = it },
            placeholder = stringResource(R.string.psst_checklist_title_placeholder),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        io.element.android.features.psstl2a.impl.PsstSectionHeader(stringResource(R.string.psst_checklist_add_item))
        items.forEachIndexed { index, text ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                io.element.android.libraries.designsystem.theme.components.TextField(
                    value = text,
                    onValueChange = { value -> items = items.toMutableList().also { it[index] = value } },
                    placeholder = stringResource(R.string.psst_checklist_item_placeholder),
                    singleLine = true,
                    modifier = Modifier.weight(1f).padding(vertical = 2.dp),
                )
                if (items.size > 1) {
                    io.element.android.libraries.designsystem.theme.components.IconButton(
                        onClick = { items = items.toMutableList().also { it.removeAt(index) } },
                    ) {
                        io.element.android.libraries.designsystem.theme.components.Icon(
                            CompoundIcons.Close(),
                            contentDescription = stringResource(R.string.psst_checklist_remove_item),
                        )
                    }
                }
            }
        }
        if (items.size < PsstChecklist.MAX_ITEMS) {
            TextButton(text = "+ " + stringResource(R.string.psst_checklist_add_item), onClick = { items = items + "" })
        }
        ListItem(
            content = { Text(stringResource(R.string.psst_checklist_allow_others)) },
            trailingContent = ListItemContent.Switch(checked = allowOthers),
            onClick = { allowOthers = !allowOthers },
        )
        io.element.android.features.psstl2a.impl.PsstFooter(
            stringResource(if (allowOthers) R.string.psst_checklist_allow_others_footer_on else R.string.psst_checklist_allow_others_footer_off)
        )
    }
}
