/*
 * PSST (R-2612, L2-09): schedule a message and the list of scheduled messages of a chat. The mode is always visible and
 * truthfully explained: encrypted chats (or unknown encryption) wait on this phone, unencrypted chats on the psst server
 * (MSC4140 delayed events).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.DefaultPsstL2bService
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.psstl2b.schedule.RoomEncryption
import io.element.android.libraries.psstl2b.schedule.ScheduleException
import io.element.android.libraries.psstl2b.schedule.ScheduleMode
import io.element.android.libraries.psstl2b.schedule.ScheduleModeResolver
import io.element.android.libraries.psstl2b.schedule.ScheduleProblem
import io.element.android.libraries.psstl2b.schedule.ScheduleRepeat
import io.element.android.libraries.psstl2b.schedule.ScheduledMessage
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Date

/** The next full hour at least ten minutes ahead (as iOS). */
internal fun defaultScheduleTime(now: Long = System.currentTimeMillis()): Long {
    val calendar = Calendar.getInstance().apply {
        timeInMillis = now + 10 * 60_000
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.HOUR_OF_DAY, 1)
    }
    return calendar.timeInMillis
}

@Composable
internal fun repeatTitle(repeat: ScheduleRepeat) = stringResource(
    when (repeat) {
        ScheduleRepeat.NEVER -> R.string.psst_l2_schedule_repeat_never
        ScheduleRepeat.DAILY -> R.string.psst_l2_schedule_repeat_daily
        ScheduleRepeat.WEEKLY -> R.string.psst_l2_schedule_repeat_weekly
        ScheduleRepeat.MONTHLY -> R.string.psst_l2_schedule_repeat_monthly
    }
)

@Composable
internal fun problemText(problem: ScheduleProblem) = stringResource(
    when (problem) {
        ScheduleProblem.SEND_FAILED -> R.string.psst_l2_schedule_problem_send_failed
        ScheduleProblem.SERVER_REJECTED -> R.string.psst_l2_schedule_problem_server_rejected
        ScheduleProblem.DELAY_TOO_LONG -> R.string.psst_l2_schedule_problem_delay_too_long
    }
)

@Composable
private fun formatTime(ms: Long): String {
    val context = LocalContext.current
    val date = Date(ms)
    return DateFormat.getMediumDateFormat(context).format(date) + " " + DateFormat.getTimeFormat(context).format(date)
}

@Composable
internal fun ScheduleComposerScreen(service: DefaultPsstL2bService, roomId: RoomId, editing: ScheduledMessage?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = service.scheduleEngine
    var body by remember { mutableStateOf(editing?.body.orEmpty()) }
    var time by remember { mutableLongStateOf(editing?.anchorMs ?: defaultScheduleTime()) }
    var repeat by remember { mutableStateOf(editing?.repeat ?: ScheduleRepeat.NEVER) }
    var mode by remember { mutableStateOf(editing?.mode ?: ScheduleMode.DEVICE) }
    var roomName by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val inPast = context.getString(R.string.psst_l2_schedule_in_past)

    LaunchedEffect(roomId) {
        val info = service.client.getRoomInfo(roomId).getOrNull()
        roomName = info?.name.orEmpty()
        if (editing == null) {
            val encryption = when (info?.isEncrypted) {
                true -> RoomEncryption.ENCRYPTED
                false -> RoomEncryption.NOT_ENCRYPTED
                null -> RoomEncryption.UNKNOWN
            }
            // Ask the server only when it matters (unencrypted room): an encrypted room never goes to the server.
            val supported = encryption == RoomEncryption.NOT_ENCRYPTED && engine.serverSupportsDelayedEvents()
            mode = ScheduleModeResolver.mode(encryption, supported)
        }
    }

    PsstScreenScaffold(
        title = stringResource(if (editing == null) R.string.psst_l2_schedule_title else R.string.psst_l2_schedule_edit_title),
        onClose = onClose,
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AssistChip(
                onClick = {},
                label = { Text(stringResource(if (mode == ScheduleMode.DEVICE) R.string.psst_l2_schedule_mode_device else R.string.psst_l2_schedule_mode_server)) },
            )
            Text(
                stringResource(if (mode == ScheduleMode.DEVICE) R.string.psst_l2_schedule_mode_device_explanation else R.string.psst_l2_schedule_mode_server_explanation),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                placeholder = { Text(stringResource(R.string.psst_l2_schedule_message_placeholder)) },
            )
            Text(stringResource(R.string.psst_l2_schedule_when), style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val c = Calendar.getInstance().apply { timeInMillis = time }
                    DatePickerDialog(context, { _, y, m, d ->
                        time = Calendar.getInstance().apply { timeInMillis = time; set(y, m, d) }.timeInMillis
                    }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
                }) { Text(DateFormat.getMediumDateFormat(context).format(Date(time))) }
                OutlinedButton(onClick = {
                    val c = Calendar.getInstance().apply { timeInMillis = time }
                    TimePickerDialog(context, { _, h, min ->
                        time = Calendar.getInstance().apply {
                            timeInMillis = time
                            set(Calendar.HOUR_OF_DAY, h)
                            set(Calendar.MINUTE, min)
                            set(Calendar.SECOND, 0)
                            set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                    }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
                }) { Text(DateFormat.getTimeFormat(context).format(Date(time))) }
            }
            Text(stringResource(R.string.psst_l2_schedule_repeat), style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ScheduleRepeat.entries.forEach { option ->
                    FilterChip(selected = repeat == option, onClick = { repeat = option }, label = { Text(repeatTitle(option)) })
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text(
                stringResource(if (mode == ScheduleMode.DEVICE) R.string.psst_l2_schedule_footer_device else R.string.psst_l2_schedule_footer_server),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        val problemTexts = mapOf(
            ScheduleProblem.SEND_FAILED to stringResource(R.string.psst_l2_schedule_problem_send_failed),
            ScheduleProblem.SERVER_REJECTED to stringResource(R.string.psst_l2_schedule_problem_server_rejected),
            ScheduleProblem.DELAY_TOO_LONG to stringResource(R.string.psst_l2_schedule_problem_delay_too_long),
        )
        Button(
            onClick = {
                if (time <= System.currentTimeMillis()) {
                    error = inPast
                    return@Button
                }
                busy = true
                scope.launch {
                    val result = if (editing == null) {
                        engine.schedule(roomId.value, roomName, body.trim(), time, repeat, mode)
                    } else {
                        engine.update(editing.id, body.trim(), time, repeat)
                    }
                    busy = false
                    result.onSuccess { onClose() }.onFailure {
                        error = problemTexts[(it as? ScheduleException)?.problem ?: ScheduleProblem.SEND_FAILED]
                    }
                }
            },
            enabled = body.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        ) { Text(stringResource(R.string.psst_l2_schedule_save)) }
    }
}

@Composable
internal fun ScheduledListScreen(service: DefaultPsstL2bService, roomId: RoomId, onClose: () -> Unit) {
    val engine = service.scheduleEngine
    val scope = rememberCoroutineScope()
    val all by engine.messages.collectAsState()
    val messages = all.filter { it.roomId == roomId.value }
    var editing by remember { mutableStateOf<ScheduledMessage?>(null) }
    var actions by remember { mutableStateOf<ScheduledMessage?>(null) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { engine.refreshList() }

    editing?.let {
        ScheduleComposerScreen(service, roomId, it) { editing = null }
        return
    }
    if (creating) {
        ScheduleComposerScreen(service, roomId, null) { creating = false }
        return
    }
    PsstScreenScaffold(title = stringResource(R.string.psst_l2_schedule_list_title), onClose = onClose) {
        if (engine.isStoreUnavailable) Text(stringResource(R.string.psst_l2_schedule_store_locked), color = MaterialTheme.colorScheme.error)
        if (messages.isEmpty()) CenterText(stringResource(R.string.psst_l2_schedule_list_empty))
        LazyColumn(Modifier.weight(1f)) {
            items(messages, key = { it.id }) { message ->
                Column(Modifier.fillMaxWidth().clickable { actions = message }.padding(vertical = 10.dp)) {
                    Text(message.body, style = MaterialTheme.typography.bodyLarge, maxLines = 3)
                    val next = message.nextTimeMs(engine.zone())
                    val line = listOfNotNull(
                        next?.let { formatTime(it) },
                        repeatTitle(message.repeat),
                        stringResource(if (message.mode == ScheduleMode.DEVICE) R.string.psst_l2_schedule_mode_device else R.string.psst_l2_schedule_mode_server),
                        message.sentCount.takeIf { it > 0 }?.let { stringResource(R.string.psst_l2_schedule_sent_count, it) },
                    ).joinToString(" · ")
                    Text(line, style = MaterialTheme.typography.bodySmall)
                    message.problem?.let { Text(problemText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                HorizontalDivider()
            }
        }
        Text(stringResource(R.string.psst_l2_schedule_list_footer), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
        Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Text(stringResource(R.string.psst_l2_attach_schedule))
        }
    }
    actions?.let { message ->
        AlertDialog(
            onDismissRequest = { actions = null },
            title = { Text(message.body, maxLines = 2) },
            text = {
                Column {
                    TextButton(onClick = { actions = null; editing = message }) { Text(stringResource(R.string.psst_l2_schedule_edit_title)) }
                    TextButton(onClick = { actions = null; scope.launch { engine.sendImmediately(message.id) } }) {
                        Text(stringResource(R.string.psst_l2_schedule_send_now))
                    }
                    TextButton(onClick = { actions = null; scope.launch { engine.cancel(message.id) } }) {
                        Text(stringResource(R.string.psst_l2_schedule_cancel_message), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { actions = null }) { Text(stringResource(R.string.psst_l2_close)) } },
        )
    }
}
