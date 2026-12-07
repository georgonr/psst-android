/*
 * PSST (R-2701-UX, C/H): „Pomocník“ / “Help” and „Dokumentácia“ / “Documentation” in the settings. The topics open
 * psst.pro/docs/<sk|en>/<slug> in the browser — the text lives on the web only.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.preferences.impl.root

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.preferences.impl.R
import io.element.android.libraries.androidutils.system.openUrlInExternalApp
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.psstl2a.PsstHelp

/** The two entries of the settings: the topic list and the documentation index. */
@Composable
internal fun PsstHelpItems() {
    val context = LocalContext.current
    var showTopics by remember { mutableStateOf(false) }
    ListItem(
        content = { Text(stringResource(R.string.psst_help)) },
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Help())),
        onClick = { showTopics = true },
    )
    ListItem(
        content = { Text(stringResource(R.string.psst_help_docs)) },
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Document())),
        onClick = { context.openUrlInExternalApp(PsstHelp.indexUrl(uiLanguage(context))) },
    )
    if (showTopics) {
        Dialog(
            onDismissRequest = { showTopics = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            PsstHelpTopicsView(onBack = { showTopics = false })
        }
    }
}

private fun uiLanguage(context: android.content.Context): String = context.resources.configuration.locales[0].language

@Composable
internal fun PsstHelpTopicsView(onBack: () -> Unit) {
    val context = LocalContext.current
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                titleStr = stringResource(R.string.psst_help),
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.padding(padding)) {
            item {
                Text(
                    text = stringResource(R.string.psst_help_intro),
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = ElementTheme.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(PsstHelp.TOPICS) { slug ->
                ListItem(
                    content = { Text(stringResource(topicTitle(slug))) },
                    trailingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.PopOut())),
                    onClick = { context.openUrlInExternalApp(PsstHelp.topicUrl(uiLanguage(context), slug)) },
                )
            }
            item {
                ListItem(
                    content = { Text(stringResource(R.string.psst_help_docs)) },
                    leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Document())),
                    onClick = { context.openUrlInExternalApp(PsstHelp.indexUrl(uiLanguage(context))) },
                )
            }
        }
    }
}

private fun topicTitle(slug: String): Int = when (slug) {
    "first-steps" -> R.string.psst_help_topic_first_steps
    "account" -> R.string.psst_help_topic_account
    "verification" -> R.string.psst_help_topic_verification
    "chats" -> R.string.psst_help_topic_chats
    "groups" -> R.string.psst_help_topic_groups
    "channels" -> R.string.psst_help_topic_channels
    "communities" -> R.string.psst_help_topic_communities
    "threads" -> R.string.psst_help_topic_threads
    "walkie-talkie" -> R.string.psst_help_topic_walkie_talkie
    "calls" -> R.string.psst_help_topic_calls
    "round-video" -> R.string.psst_help_topic_round_video
    "screen-protection" -> R.string.psst_help_topic_screen_protection
    "welcome" -> R.string.psst_help_topic_welcome
    "lora" -> R.string.psst_help_topic_lora
    "notifications" -> R.string.psst_help_topic_notifications
    "desktop-web" -> R.string.psst_help_topic_desktop_web
    "install" -> R.string.psst_help_topic_install
    "privacy" -> R.string.psst_help_topic_privacy
    "faq" -> R.string.psst_help_topic_faq
    else -> R.string.psst_help_topic_changelog
}
