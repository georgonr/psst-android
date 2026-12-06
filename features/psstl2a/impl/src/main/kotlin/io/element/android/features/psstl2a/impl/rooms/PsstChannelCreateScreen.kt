/*
 * PSST (R-2612, L2-02): the "New channel" screen.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.rooms

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesBinding
import io.element.android.annotations.ContributesNode
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.psstl2a.api.PsstChannelCreateEntryPoint
import io.element.android.features.psstl2a.api.R
import io.element.android.features.psstl2a.impl.PsstFooter
import io.element.android.features.psstl2a.impl.PsstSectionHeader
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.createNode
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstChannelAccess
import io.element.android.libraries.psstl2a.PsstChannelCreationRequest
import io.element.android.libraries.psstl2a.PsstChannelSpecs
import io.element.android.libraries.ui.strings.CommonStrings
import io.element.android.services.toolbox.api.strings.StringProvider
import kotlinx.coroutines.launch

@ContributesBinding(AppScope::class)
class DefaultPsstChannelCreateEntryPoint : PsstChannelCreateEntryPoint {
    override fun createNode(
        parentNode: Node,
        buildContext: BuildContext,
        callback: PsstChannelCreateEntryPoint.Callback,
        communitySpaceId: RoomId?,
    ): Node = parentNode.createNode<PsstChannelCreateNode>(buildContext, listOf(callback, PsstChannelCreateEntryPoint.Inputs(communitySpaceId)))
}

@ContributesNode(SessionScope::class)
@AssistedInject
class PsstChannelCreateNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val matrixClient: MatrixClient,
    private val service: PsstL2aMatrixService,
    private val stringProvider: StringProvider,
) : Node(buildContext, plugins = plugins) {
    private val callback: PsstChannelCreateEntryPoint.Callback = callback()

    // PSST (R-2701): created in a community
    private val communitySpaceId = plugins.filterIsInstance<PsstChannelCreateEntryPoint.Inputs>().firstOrNull()?.communitySpaceId

    @Composable
    override fun View(modifier: Modifier) {
        PsstChannelCreateView(
            ownUserId = matrixClient.sessionId.value,
            communitySpaceId = communitySpaceId?.value,
            create = { request ->
                PsstChannelCreationFlow.create(
                    request = request,
                    service = service,
                    discussionName = stringProvider.getString(R.string.psst_channel_discussion_room_name, request.trimmedName),
                    discussionTopic = stringProvider.getString(R.string.psst_channel_discussion_room_topic, request.trimmedName),
                )
            },
            onCreated = { callback.onChannelCreated(it) },
            onCancel = { callback.onCancel() },
            modifier = modifier,
        )
    }
}

@Composable
internal fun PsstChannelCreateView(
    ownUserId: String,
    communitySpaceId: String? = null,
    create: suspend (PsstChannelCreationRequest) -> PsstChannelCreationResult,
    onCreated: (io.element.android.libraries.matrix.api.core.RoomId) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var topic by remember { mutableStateOf("") }
    var access by remember { mutableStateOf(PsstChannelAccess.PUBLIC_LINK) }
    var alias by remember { mutableStateOf("") }
    var aliasEdited by remember { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val request = PsstChannelCreationRequest(
        name = name,
        topic = topic,
        access = access,
        aliasLocalPart = if (access == PsstChannelAccess.PUBLIC_LINK) alias else "",
        creatorUserID = ownUserId,
        communitySpaceID = communitySpaceId,
    )
    val errors = PsstChannelSpecs.validate(request)
    Column(
        modifier = modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = stringResource(R.string.psst_channel_create_title),
            style = ElementTheme.typography.fontHeadingMdBold,
            color = ElementTheme.colors.textPrimary,
        )
        PsstFooter(stringResource(R.string.psst_channel_create_intro))
        TextField(
            value = name,
            onValueChange = {
                name = it
                if (!aliasEdited) alias = PsstChannelSpecs.suggestedAlias(it)
            },
            label = stringResource(R.string.psst_channel_create_name),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        TextField(
            value = topic,
            onValueChange = { topic = it },
            label = stringResource(R.string.psst_channel_create_topic),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        PsstSectionHeader(stringResource(R.string.psst_channel_create_access))
        ListItem(
            content = { Text(stringResource(R.string.psst_channel_access_public)) },
            leadingContent = ListItemContent.RadioButton(selected = access == PsstChannelAccess.PUBLIC_LINK),
            onClick = { access = PsstChannelAccess.PUBLIC_LINK },
        )
        ListItem(
            content = {
                Text(stringResource(if (communitySpaceId != null) R.string.psst_channel_access_community else R.string.psst_channel_access_invite))
            },
            leadingContent = ListItemContent.RadioButton(selected = access == PsstChannelAccess.INVITE_ONLY),
            onClick = { access = PsstChannelAccess.INVITE_ONLY },
        )
        PsstFooter(
            stringResource(
                when {
                    access == PsstChannelAccess.PUBLIC_LINK -> R.string.psst_channel_access_public_footer
                    communitySpaceId != null -> R.string.psst_channel_access_community_footer
                    else -> R.string.psst_channel_access_invite_footer
                }
            )
        )
        if (access == PsstChannelAccess.PUBLIC_LINK) {
            TextField(
                value = alias,
                onValueChange = {
                    aliasEdited = true
                    alias = it
                },
                label = stringResource(R.string.psst_channel_create_alias),
                singleLine = true,
                supportingText = if (errors.contains(io.element.android.libraries.psstl2a.PsstChannelValidationError.INVALID_ALIAS)) {
                    stringResource(R.string.psst_channel_create_alias_invalid)
                } else {
                    request.normalizedAlias?.let { PsstPermalinks.roomAlias("#$it:${request.serverName}") }
                        ?: stringResource(R.string.psst_channel_create_link_by_id)
                },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        PsstFooter("🔒 " + stringResource(R.string.psst_channel_create_e2ee))
        PsstFooter(stringResource(R.string.psst_channel_create_how_footer))
        error?.let {
            Text(text = stringResource(it), color = ElementTheme.colors.textCriticalPrimary, modifier = Modifier.padding(vertical = 8.dp))
        }
        Button(
            text = stringResource(R.string.psst_channel_create_action),
            enabled = errors.isEmpty() && !isCreating,
            showProgress = isCreating,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            onClick = {
                isCreating = true
                error = null
                scope.launch {
                    when (val result = create(request)) {
                        is PsstChannelCreationResult.Created -> onCreated(result.channelRoomId)
                        is PsstChannelCreationResult.Invalid -> error = R.string.psst_channel_create_invalid
                        PsstChannelCreationResult.ChannelRoomFailed -> error = R.string.psst_channel_create_failed_alias
                        PsstChannelCreationResult.DiscussionRoomFailed,
                        PsstChannelCreationResult.LinkingFailed -> error = R.string.psst_channel_create_failed_link
                    }
                    isCreating = false
                }
            },
        )
        TextButton(
            text = stringResource(CommonStrings.action_cancel),
            onClick = onCancel,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
