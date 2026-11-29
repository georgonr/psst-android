/*
 * PSST (R-2612): the psst L2 screens — GIF picker (L2-13), schedule a message / scheduled messages (L2-09), clear
 * history (L2-18), custom contact name (L2-19), local search with filters (L2-14), round video recorder (L2-06).
 * Opened through PsstL2bLauncher from the composer menu, room details, room list and profile; works on the session
 * that is on screen (PsstL2bRegistry).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.theme.Theme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.psstl2b.api.PsstL2bLauncher
import io.element.android.features.psstl2b.api.PsstL2bScreen
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.PsstL2bRegistry
import io.element.android.libraries.architecture.bindings
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId

@ContributesTo(AppScope::class)
interface PsstL2bBindings {
    fun psstL2bRegistry(): PsstL2bRegistry
}

class PsstL2bActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val service = runCatching { bindings<PsstL2bBindings>().psstL2bRegistry().current() }.getOrNull()
        val screen = intent.getStringExtra(PsstL2bLauncher.EXTRA_SCREEN)?.let { runCatching { PsstL2bScreen.valueOf(it) }.getOrNull() }
        val roomId = intent.getStringExtra(PsstL2bLauncher.EXTRA_ROOM_ID)?.let { runCatching { RoomId(it) }.getOrNull() }
        val userId = intent.getStringExtra(PsstL2bLauncher.EXTRA_USER_ID)?.let { runCatching { UserId(it) }.getOrNull() }
        if (service == null || screen == null) {
            Toast.makeText(this, R.string.psst_l2_open_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContent {
            ElementTheme(theme = if (isSystemInDarkTheme()) Theme.Dark else Theme.Light) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.systemBarsPadding().imePadding()) {
                        val close = { finish() }
                        when (screen) {
                            PsstL2bScreen.GIF -> roomId?.let { GifPickerScreen(service, it, close) }
                            PsstL2bScreen.SCHEDULE -> roomId?.let { ScheduleComposerScreen(service, it, null, close) }
                            PsstL2bScreen.SCHEDULED_LIST -> roomId?.let { ScheduledListScreen(service, it, close) }
                            PsstL2bScreen.CLEAR_HISTORY -> roomId?.let { ClearHistoryScreen(service, it, close) }
                            PsstL2bScreen.NICKNAME -> userId?.let { NicknameScreen(service, it, close) }
                            PsstL2bScreen.SEARCH -> LocalSearchScreen(service, roomId, close)
                            PsstL2bScreen.ROUND_VIDEO -> roomId?.let { RoundVideoScreen(service, it, close) }
                        }
                    }
                }
            }
        }
    }
}

/** Title bar with a close button + the screen's column. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PsstScreenScaffold(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = {
                IconButton(onClick = onClose) {
                    Icon(CompoundIcons.Close(), contentDescription = stringResource(R.string.psst_l2_close))
                }
            },
        )
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), content = content)
    }
}

