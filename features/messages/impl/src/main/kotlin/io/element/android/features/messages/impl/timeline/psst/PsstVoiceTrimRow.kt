/*
 * PSST (R-2612, L2-07): "Trim voice message" above the composer while a recorded voice message waits to be sent — a range
 * slider over the waveform (at least 1 s stays selected), then the cut replaces the recording for preview and sending.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.features.psstl2b.api.R
import io.element.android.libraries.psstl2b.content.PsstTrimRange

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PsstVoiceTrimRow(durationMs: Long, waveform: List<Float>, onTrim: (startMs: Long, endMs: Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.psst_l2_voice_trim_title)) }
    if (!open) return
    var range by remember { mutableStateOf(0f..1f) }
    val trim = PsstTrimRange(durationMs).apply {
        setEnd((range.endInclusive * durationMs).toLong())
        setStart((range.start * durationMs).toLong())
    }
    val color = MaterialTheme.colorScheme.primary
    val dim = MaterialTheme.colorScheme.outlineVariant
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.psst_l2_voice_trim_title)) },
        text = {
            Column {
                Text(stringResource(R.string.psst_l2_voice_trim_hint), style = MaterialTheme.typography.bodySmall)
                Canvas(Modifier.fillMaxWidth().height(48.dp)) {
                    if (waveform.isEmpty()) return@Canvas
                    val step = size.width / waveform.size
                    waveform.forEachIndexed { i, level ->
                        val x = i * step + step / 2
                        val fraction = i.toFloat() / waveform.size
                        val h = maxOf(2f, level * size.height)
                        drawLine(
                            color = if (fraction >= trim.startFraction && fraction <= trim.endFraction) color else dim,
                            start = Offset(x, (size.height - h) / 2),
                            end = Offset(x, (size.height + h) / 2),
                            strokeWidth = maxOf(1f, step * 0.6f),
                        )
                    }
                }
                RangeSlider(value = range, onValueChange = { range = it })
                Text(stringResource(R.string.psst_l2_voice_trim_length, "%.1f s".format(trim.lengthMs / 1000.0)))
            }
        },
        confirmButton = {
            TextButton(
                enabled = trim.canTrim && !trim.isFullRange,
                onClick = {
                    open = false
                    onTrim(trim.startMs, trim.endMs)
                },
            ) { Text(stringResource(R.string.psst_l2_voice_trim_apply)) }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.psst_l2_cancel)) } },
    )
}
