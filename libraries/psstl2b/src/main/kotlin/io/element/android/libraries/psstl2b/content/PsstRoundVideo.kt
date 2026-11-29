/*
 * PSST (R-2612, L2-06 / L2-07): round video messages (limits, encode settings, the event marker) and trimming a voice
 * message before it is sent — port of iOS PsstContent/RoundVideo/PsstRoundVideo.swift + VoiceTrim/PsstVoiceTrim.swift.
 *
 * A round video is a standard `m.video` (encrypted file + encrypted thumbnail, like a gallery video) whose `info` carries
 * MSC4546 `circle: true` (Rust SDK `VideoInfo.circle`) and whose content additionally carries
 * `"eu.macet.psst.round_video": true`. Clients that know neither just show a normal square video.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b.content

import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asBoolean
import io.element.android.libraries.psstl2b.common.asObject
import kotlinx.serialization.json.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

object PsstRoundVideo {
    const val MARKER_KEY = "eu.macet.psst.round_video"
    const val MAX_DURATION_MS = 60_000L
    const val MIN_DURATION_MS = 500L
    const val SIDE = 384
    const val FRAME_RATE = 30
    const val VIDEO_BIT_RATE = 1_000_000
    const val AUDIO_BIT_RATE = 64_000
    const val AUDIO_SAMPLE_RATE = 44_100
    const val AUDIO_CHANNELS = 1
    const val MIME_TYPE = "video/mp4"
    const val THUMBNAIL_MIME_TYPE = "image/jpeg"

    /** Upper bound of the file size at the maximum length (+ ~5 % container overhead). */
    val estimatedMaxFileSize: Long get() = ((VIDEO_BIT_RATE + AUDIO_BIT_RATE).toDouble() * (MAX_DURATION_MS / 1000.0) / 8 * 1.05).toLong()

    /** The same upload rule as every attachment: the homeserver's `m.upload.size`. */
    fun fits(fileSize: Long, maxUploadSize: Long?): Boolean = maxUploadSize == null || maxUploadSize <= 0 || fileSize <= maxUploadSize

    /** Extra top-level content merged into the m.video event (UploadParameters.extraContentJson). */
    const val EXTRA_CONTENT_JSON = "{\"$MARKER_KEY\":true}"

    /** True when an event (whole event JSON or content only) is marked as a round video. */
    fun isRoundVideo(eventJson: String?): Boolean {
        val obj = PsstJson.obj(eventJson) ?: return false
        return isRoundVideo(obj["content"].asObject() ?: obj)
    }

    fun isRoundVideo(content: JsonObject): Boolean {
        if (content[MARKER_KEY].asBoolean() == true) return true
        // MSC4546 (stable and unstable spellings), so round videos from other clients render round too.
        val info = content["info"].asObject() ?: return false
        return info["circle"].asBoolean() == true || info["org.matrix.msc4546.circle"].asBoolean() == true
    }

    /** File name = `body` of the m.video event, i.e. what other clients show as the file name. */
    fun filename(date: Date = Date(), timeZone: TimeZone = TimeZone.getDefault()): String {
        val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).apply { this.timeZone = timeZone }
        return "psst-round-video-${formatter.format(date)}.mp4"
    }
}

/** Selected part of a recording, in ms. Handles are clamped so at least [MIN_LENGTH_MS] stays selected. */
class PsstTrimRange(duration: Long, start: Long = 0, end: Long? = null) {
    val durationMs: Long = maxOf(0, duration)
    var startMs: Long = 0
        private set
    var endMs: Long = durationMs
        private set

    init {
        setStart(start)
        setEnd(end ?: durationMs)
    }

    val effectiveMinLength: Long get() = minOf(MIN_LENGTH_MS, durationMs)
    val lengthMs: Long get() = endMs - startMs
    val startFraction: Double get() = if (durationMs > 0) startMs.toDouble() / durationMs else 0.0
    val endFraction: Double get() = if (durationMs > 0) endMs.toDouble() / durationMs else 1.0

    /** Nothing to cut (within 50 ms at each end). */
    val isFullRange: Boolean get() = startMs < 50 && durationMs - endMs < 50
    val canTrim: Boolean get() = durationMs > MIN_LENGTH_MS

    fun setStart(value: Long) {
        startMs = maxOf(0, minOf(maxOf(0, value), endMs - effectiveMinLength))
    }

    fun setEnd(value: Long) {
        endMs = minOf(durationMs, maxOf(minOf(durationMs, value), startMs + effectiveMinLength))
    }

    fun setStartFraction(fraction: Double) = setStart((fraction * durationMs).roundToLong())
    fun setEndFraction(fraction: Double) = setEnd((fraction * durationMs).roundToLong())

    /** Waveform samples of the selected part (a waveform of `samples.size` buckets over the whole duration). */
    fun slice(samples: List<Float>): List<Float> {
        if (samples.isEmpty() || durationMs <= 0) return samples
        val lower = minOf(samples.size - 1, maxOf(0, kotlin.math.floor(startFraction * samples.size).toInt()))
        val upper = minOf(samples.size, maxOf(lower + 1, kotlin.math.ceil(endFraction * samples.size).toInt()))
        return samples.subList(lower, upper)
    }

    companion object {
        const val MIN_LENGTH_MS = 1_000L
    }
}
