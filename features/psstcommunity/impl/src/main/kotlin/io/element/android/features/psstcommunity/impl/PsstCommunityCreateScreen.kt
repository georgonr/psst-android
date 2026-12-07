/*
 * PSST (R-2701, A): the "New community" screen — name, description, icon, who can join.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstcommunity.impl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import io.element.android.features.psstcommunity.api.PsstCommunityCreateEntryPoint
import io.element.android.features.psstcommunity.api.PsstCommunityService
import io.element.android.features.psstcommunity.api.R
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
import io.element.android.libraries.psstcommunity.PsstCommunityAccess
import io.element.android.libraries.psstcommunity.PsstCommunityCreationRequest
import io.element.android.libraries.psstcommunity.PsstCommunitySpecs
import io.element.android.libraries.ui.strings.CommonStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@ContributesBinding(AppScope::class)
class DefaultPsstCommunityCreateEntryPoint : PsstCommunityCreateEntryPoint {
    override fun createNode(parentNode: Node, buildContext: BuildContext, callback: PsstCommunityCreateEntryPoint.Callback): Node =
        parentNode.createNode<PsstCommunityCreateNode>(buildContext, listOf(callback))
}

@ContributesNode(SessionScope::class)
@AssistedInject
class PsstCommunityCreateNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val matrixClient: MatrixClient,
    private val communityService: PsstCommunityService,
) : Node(buildContext, plugins = plugins) {
    private val callback: PsstCommunityCreateEntryPoint.Callback = callback()

    @Composable
    override fun View(modifier: Modifier) {
        val context = LocalContext.current
        // PSST (R-2701-UX, B3): the announcements channel is named in the creator's UI language at creation
        // („Oznámenia“ / “Announcements”), read from the screen's own resources; existing rooms are never renamed.
        val announcementsName = stringResource(R.string.psst_community_announcements)
        PsstCommunityCreateView(
            create = { name, description, access, icon ->
                val avatarUrl = icon?.let { uri ->
                    val bytes = withContext(Dispatchers.IO) { runCatching { scaledJpeg(context, uri) }.getOrNull() }
                    bytes?.let { matrixClient.uploadMedia("image/jpeg", it).getOrNull() }
                }
                communityService.createCommunity(
                    request = PsstCommunityCreationRequest(
                        name = name,
                        description = description,
                        access = access,
                        creatorUserID = matrixClient.sessionId.value,
                        avatarUrl = avatarUrl,
                    ),
                    announcementsName = announcementsName,
                )
            },
            onCreated = { callback.onCommunityCreated(it) },
            onCancel = { callback.onCancel() },
            modifier = modifier,
        )
    }
}

/** The icon as a JPEG of at most 512 px (an avatar, like group icons). */
private fun scaledJpeg(context: Context, uri: Uri): ByteArray {
    val original = context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) } ?: error("Not an image")
    val scale = minOf(1f, ICON_SIZE.toFloat() / maxOf(original.width, original.height))
    val bitmap = if (scale < 1f) {
        Bitmap.createScaledBitmap(original, (original.width * scale).toInt(), (original.height * scale).toInt(), true)
    } else {
        original
    }
    return ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        out.toByteArray()
    }
}

private const val ICON_SIZE = 512
private const val JPEG_QUALITY = 85

@Composable
internal fun PsstCommunityCreateView(
    create: suspend (name: String, description: String, access: PsstCommunityAccess, icon: Uri?) -> Result<RoomId>,
    onCreated: (RoomId) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var access by remember { mutableStateOf(PsstCommunityAccess.ANYONE_WITH_LINK) }
    var icon by remember { mutableStateOf<Uri?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) icon = uri }
    val isValid = PsstCommunitySpecs.isValid(PsstCommunityCreationRequest(name = name, creatorUserID = ""))
    Column(
        modifier = modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = stringResource(R.string.psst_community_create_title),
            style = ElementTheme.typography.fontHeadingMdBold,
            color = ElementTheme.colors.textPrimary,
        )
        Footer(stringResource(R.string.psst_community_create_intro))
        TextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.psst_community_name),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        TextField(
            value = description,
            onValueChange = { description = it },
            label = stringResource(R.string.psst_community_description),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            TextButton(
                text = (if (icon != null) "✓ " else "") + stringResource(R.string.psst_community_icon_choose),
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            )
            if (icon != null) TextButton(text = stringResource(R.string.psst_community_icon_remove), onClick = { icon = null })
        }
        Text(
            text = stringResource(R.string.psst_community_access),
            style = ElementTheme.typography.fontBodySmMedium,
            color = ElementTheme.colors.textSecondary,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        )
        ListItem(
            content = { Text(stringResource(R.string.psst_community_access_link)) },
            leadingContent = ListItemContent.RadioButton(selected = access == PsstCommunityAccess.ANYONE_WITH_LINK),
            onClick = { access = PsstCommunityAccess.ANYONE_WITH_LINK },
        )
        ListItem(
            content = { Text(stringResource(R.string.psst_community_access_approval)) },
            leadingContent = ListItemContent.RadioButton(selected = access == PsstCommunityAccess.ON_APPROVAL),
            onClick = { access = PsstCommunityAccess.ON_APPROVAL },
        )
        Footer(
            stringResource(
                if (access == PsstCommunityAccess.ANYONE_WITH_LINK) R.string.psst_community_access_link_footer else R.string.psst_community_access_approval_footer
            )
        )
        Footer(stringResource(R.string.psst_community_privacy_footer))
        if (failed) {
            Text(
                text = stringResource(R.string.psst_community_create_failed),
                color = ElementTheme.colors.textCriticalPrimary,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        Button(
            text = stringResource(R.string.psst_community_create_action),
            enabled = isValid && !isCreating,
            showProgress = isCreating,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            onClick = {
                isCreating = true
                failed = false
                scope.launch {
                    create(name, description, access, icon)
                        .onSuccess(onCreated)
                        .onFailure { failed = true }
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

@Composable
internal fun Footer(text: String) {
    Text(
        text = text,
        style = ElementTheme.typography.fontBodySmRegular,
        color = ElementTheme.colors.textSecondary,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}
