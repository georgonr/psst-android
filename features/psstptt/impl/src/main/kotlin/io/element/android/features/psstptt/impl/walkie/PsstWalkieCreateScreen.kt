/*
 * PSST (R-2701-UX, A2): „+ Nová vysielačka“ — three choices with one-line descriptions:
 *   (a) „S jedným kontaktom“      contact picker, single select (the existing 1:1 walkie room is reused)
 *   (b) „Izba s viacerými ľuďmi“  multi-select and a name (default „Vysielačka“)
 *   (c) „Pre komunitu“            a community where I am PL ≥ 50, then „Nová izba pre celú komunitu“ (name) or
 *                                 „Zapnúť v existujúcej skupine alebo kanáli“ (list)
 * After creating, the walkie room screen opens.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.psstptt.api.PsstWalkieChoice
import io.element.android.features.psstptt.api.PsstWalkieEntryPoint
import io.element.android.features.psstptt.api.PsstWalkiePerson
import io.element.android.features.psstptt.api.PsstWalkieService
import io.element.android.features.psstptt.api.R
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextField
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@ContributesNode(SessionScope::class)
@AssistedInject
class PsstWalkieCreateNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val service: PsstWalkieService,
) : Node(buildContext, plugins = plugins) {
    private val callback: PsstWalkieEntryPoint.Callback = callback()

    @Composable
    override fun View(modifier: Modifier) {
        PsstWalkieCreateView(
            service = service,
            onCreated = { callback.openWalkie(it, replaceCurrent = true) },
            onClose = { callback.close() },
            modifier = modifier,
        )
    }
}

private sealed interface Step {
    data object Choose : Step
    data object Direct : Step
    data object Group : Step
    data object Community : Step
    data class CommunityOptions(val community: PsstWalkieChoice) : Step
    data class CommunityNew(val community: PsstWalkieChoice) : Step
    data class CommunityExisting(val community: PsstWalkieChoice) : Step
}

@Composable
internal fun PsstWalkieCreateView(
    service: PsstWalkieService,
    onCreated: (RoomId) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var step by remember { mutableStateOf<Step>(Step.Choose) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun back() {
        failed = false
        step = when (val current = step) {
            Step.Choose -> {
                onClose()
                Step.Choose
            }
            is Step.CommunityNew -> Step.CommunityOptions(current.community)
            is Step.CommunityExisting -> Step.CommunityOptions(current.community)
            is Step.CommunityOptions -> Step.Community
            else -> Step.Choose
        }
    }

    fun run(block: suspend () -> Result<RoomId>) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            block().onSuccess(onCreated).onFailure { failed = true }
            busy = false
        }
    }
    BackHandler(enabled = step != Step.Choose) { back() }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                titleStr = when (step) {
                    Step.Choose -> stringResource(R.string.psst_walkie_new_title)
                    Step.Direct -> stringResource(R.string.psst_walkie_pick_contact)
                    Step.Group -> stringResource(R.string.psst_walkie_kind_group)
                    Step.Community -> stringResource(R.string.psst_walkie_pick_community)
                    is Step.CommunityOptions -> (step as Step.CommunityOptions).community.name
                    is Step.CommunityNew -> stringResource(R.string.psst_walkie_community_new)
                    is Step.CommunityExisting -> stringResource(R.string.psst_walkie_community_existing)
                },
                navigationIcon = { BackButton(onClick = ::back) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            if (failed) {
                Text(
                    text = stringResource(R.string.psst_walkie_create_failed),
                    color = ElementTheme.colors.textCriticalPrimary,
                    modifier = Modifier.padding(16.dp),
                )
            }
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.padding(16.dp))
            }
            when (val current = step) {
                Step.Choose -> {
                    Option(R.string.psst_walkie_kind_direct, R.string.psst_walkie_kind_direct_desc) { step = Step.Direct }
                    Option(R.string.psst_walkie_kind_group, R.string.psst_walkie_kind_group_desc) { step = Step.Group }
                    Option(R.string.psst_walkie_kind_community, R.string.psst_walkie_kind_community_desc) { step = Step.Community }
                }
                Step.Direct -> PeoplePicker(service = service, multiple = false, selected = emptyList(), onToggle = { person ->
                    run { service.openOrCreateDirect(person.userId) }
                })
                Step.Group -> GroupStep(service = service, busy = busy, onCreate = { name, people -> run { service.createGroup(name, people) } })
                Step.Community -> CommunityList(service = service, onPick = { step = Step.CommunityOptions(it) })
                is Step.CommunityOptions -> {
                    Option(R.string.psst_walkie_community_new, null) { step = Step.CommunityNew(current.community) }
                    Option(R.string.psst_walkie_community_existing, null) { step = Step.CommunityExisting(current.community) }
                }
                is Step.CommunityNew -> NameStep(busy = busy) { name -> run { service.createForCommunity(current.community.roomId, name) } }
                is Step.CommunityExisting -> ExistingRooms(service = service, spaceId = current.community.roomId, onPick = { room ->
                    run { service.enable(room.roomId).map { room.roomId } }
                })
            }
        }
    }
}

@Composable
private fun Option(title: Int, description: Int?, onClick: () -> Unit) {
    ListItem(
        content = { Text(stringResource(title)) },
        supportingContent = description?.let { { Text(stringResource(it)) } },
        onClick = onClick,
    )
}

@Composable
private fun PeoplePicker(
    service: PsstWalkieService,
    multiple: Boolean,
    selected: List<UserId>,
    onToggle: (PsstWalkiePerson) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var people by remember { mutableStateOf<List<PsstWalkiePerson>>(emptyList()) }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) delay(SEARCH_DEBOUNCE_MS)
        people = service.people(query)
    }
    Column(modifier = modifier) {
        TextField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.psst_walkie_search_people),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyColumn {
            items(people, key = { it.userId.value }) { person ->
                ListItem(
                    leadingContent = ListItemContent.Custom { _ ->
                        Avatar(AvatarData(person.userId.value, person.name, person.avatarUrl, AvatarSize.UserListItem), AvatarType.User)
                    },
                    content = { Text(person.name) },
                    supportingContent = { Text(person.userId.value) },
                    trailingContent = if (multiple) ListItemContent.Checkbox(checked = person.userId in selected) else null,
                    onClick = { onToggle(person) },
                )
            }
        }
    }
}

@Composable
private fun GroupStep(service: PsstWalkieService, busy: Boolean, onCreate: (String, List<UserId>) -> Unit) {
    val defaultName = stringResource(R.string.psst_walkie_default_name)
    var name by remember { mutableStateOf(defaultName) }
    val selected = remember { mutableStateListOf<UserId>() }
    Column {
        TextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.psst_walkie_name),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Button(
            text = stringResource(R.string.psst_walkie_create),
            enabled = !busy && name.isNotBlank() && selected.isNotEmpty(),
            onClick = { onCreate(name.trim(), selected.toList()) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
        Text(
            text = stringResource(R.string.psst_walkie_pick_people),
            style = ElementTheme.typography.fontBodySmMedium,
            color = ElementTheme.colors.textSecondary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp),
        )
        PeoplePicker(service = service, multiple = true, selected = selected, onToggle = { person ->
            if (person.userId in selected) selected.remove(person.userId) else selected.add(person.userId)
        })
    }
}

@Composable
private fun NameStep(busy: Boolean, onCreate: (String) -> Unit) {
    val defaultName = stringResource(R.string.psst_walkie_default_name)
    var name by remember { mutableStateOf(defaultName) }
    Column(modifier = Modifier.padding(16.dp)) {
        TextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.psst_walkie_name),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            text = stringResource(R.string.psst_walkie_create),
            enabled = !busy && name.isNotBlank(),
            onClick = { onCreate(name.trim()) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
        )
    }
}

@Composable
private fun CommunityList(service: PsstWalkieService, onPick: (PsstWalkieChoice) -> Unit) {
    var communities by remember { mutableStateOf<List<PsstWalkieChoice>?>(null) }
    LaunchedEffect(Unit) { communities = service.adminCommunities() }
    ChoiceList(choices = communities, empty = R.string.psst_walkie_community_none, onPick = onPick, isSpace = true)
}

@Composable
private fun ExistingRooms(service: PsstWalkieService, spaceId: RoomId, onPick: (PsstWalkieChoice) -> Unit) {
    var rooms by remember { mutableStateOf<List<PsstWalkieChoice>?>(null) }
    LaunchedEffect(spaceId) { rooms = service.adminRoomsOf(spaceId) }
    ChoiceList(choices = rooms, empty = R.string.psst_walkie_community_no_rooms, onPick = onPick, isSpace = false)
}

@Composable
private fun ChoiceList(choices: List<PsstWalkieChoice>?, empty: Int, onPick: (PsstWalkieChoice) -> Unit, isSpace: Boolean) {
    when {
        choices == null -> CircularProgressIndicator(modifier = Modifier.padding(16.dp))
        choices.isEmpty() -> Text(
            text = stringResource(empty),
            color = ElementTheme.colors.textSecondary,
            modifier = Modifier.padding(16.dp),
        )
        else -> LazyColumn {
            items(choices, key = { it.roomId.value }) { choice ->
                ListItem(
                    leadingContent = ListItemContent.Custom { _ ->
                        Avatar(
                            AvatarData(choice.roomId.value, choice.name, choice.avatarUrl, AvatarSize.UserListItem),
                            if (isSpace) AvatarType.Space() else AvatarType.Room(),
                        )
                    },
                    content = { Text(choice.name) },
                    onClick = { onPick(choice) },
                )
            }
        }
    }
}

private const val SEARCH_DEBOUNCE_MS = 300L
