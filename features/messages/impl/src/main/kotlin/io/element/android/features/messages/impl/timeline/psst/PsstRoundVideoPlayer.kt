/*
 * PSST (R-2701): a round video message plays inline in its timeline bubble — port of iOS PsstContent
 * RoundVideo/PsstRoundVideoViews.swift (PsstRoundVideoPlayback). Tap plays it with sound, tap again pauses, a ring
 * shows the progress; at the end it rewinds and pauses. Only one round video of a room plays at a time. The decrypted
 * file is kept in the app cache (like voice messages), indexed by its mxc URI.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.Binds
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.SingleIn
import io.element.android.features.messages.impl.timeline.di.TimelineItemEventContentKey
import io.element.android.features.messages.impl.timeline.di.TimelineItemPresenterFactory
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemVideoContent
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.di.CacheDirectory
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.media.MatrixMediaLoader
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrix.api.mxc.MxcTools
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

enum class PsstRoundVideoPhase { IDLE, LOADING, PLAYING, PAUSED, FAILED }

/** What a tap does (pure, see [PsstRoundVideoPlayback.onTap]). */
data class PsstRoundVideoTransition(val phase: PsstRoundVideoPhase, val needsLoad: Boolean)

object PsstRoundVideoPlayback {
    /** iOS PsstRoundVideoPlayback.toggle: idle/failed → load, loading → nothing, playing ⇄ paused. */
    fun onTap(phase: PsstRoundVideoPhase, hasFile: Boolean): PsstRoundVideoTransition = when (phase) {
        PsstRoundVideoPhase.IDLE, PsstRoundVideoPhase.FAILED ->
            if (hasFile) PsstRoundVideoTransition(PsstRoundVideoPhase.PLAYING, false) else PsstRoundVideoTransition(PsstRoundVideoPhase.LOADING, true)
        PsstRoundVideoPhase.LOADING -> PsstRoundVideoTransition(PsstRoundVideoPhase.LOADING, false)
        PsstRoundVideoPhase.PLAYING -> PsstRoundVideoTransition(PsstRoundVideoPhase.PAUSED, false)
        PsstRoundVideoPhase.PAUSED -> PsstRoundVideoTransition(PsstRoundVideoPhase.PLAYING, false)
    }

    /** Ring progress 0…1 (0 when the duration is unknown). */
    fun progress(positionMs: Long, durationMs: Long): Float =
        if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /** "m:ss" of the remaining time while playing / paused, of the whole video otherwise. */
    fun label(phase: PsstRoundVideoPhase, positionMs: Long, durationMs: Long): String {
        val ms = when (phase) {
            PsstRoundVideoPhase.PLAYING, PsstRoundVideoPhase.PAUSED -> maxOf(0, durationMs - positionMs)
            else -> durationMs
        }
        val seconds = ((ms + 999) / 1000).toInt()
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }
}

sealed interface PsstRoundVideoEvent {
    data object Tap : PsstRoundVideoEvent

    /** Played to the end (the player rewinds). */
    data object Ended : PsstRoundVideoEvent

    /** The bubble left the screen: the player is released. */
    data object Stop : PsstRoundVideoEvent
}

data class PsstRoundVideoState(
    val phase: PsstRoundVideoPhase,
    /** The decrypted video, once loaded. */
    val file: File?,
    val eventSink: (PsstRoundVideoEvent) -> Unit,
) {
    val isPlaying: Boolean get() = phase == PsstRoundVideoPhase.PLAYING
}

fun aPsstRoundVideoState(phase: PsstRoundVideoPhase = PsstRoundVideoPhase.IDLE) = PsstRoundVideoState(phase = phase, file = null, eventSink = {})

/** Which round video of the room plays (by its mxc URL); starting one pauses the others. */
@SingleIn(RoomScope::class)
@Inject
class PsstRoundVideoCoordinator {
    val playing = MutableStateFlow<String?>(null)
}

/** Fetches the decrypted video file. */
fun interface PsstRoundVideoFileLoader {
    suspend fun load(source: MediaSource, mimeType: String?, filename: String?): Result<File>
}

@ContributesBinding(RoomScope::class)
class DefaultPsstRoundVideoFileLoader(
    @CacheDirectory private val cacheDir: File,
    private val mxcTools: MxcTools,
    private val mediaLoader: MatrixMediaLoader,
) : PsstRoundVideoFileLoader {
    override suspend fun load(source: MediaSource, mimeType: String?, filename: String?): Result<File> {
        val cached = mxcTools.mxcUri2FilePath(source.safeUrl)?.let { File(File(cacheDir, CACHE_SUBDIR), it) }
            ?: return Result.failure(IllegalStateException("Invalid mxc URI"))
        if (cached.exists()) return Result.success(cached)
        return mediaLoader.downloadMediaFile(source = source, mimeType = mimeType, filename = filename).mapCatching { mediaFile ->
            mediaFile.use {
                cached.parentFile?.mkdirs()
                check(it.persist(cached.path)) { "Failed to move file to cache" }
                cached
            }
        }
    }

    private companion object {
        /** Under temp/, which the app clears like the voice message cache. */
        const val CACHE_SUBDIR = "temp/psst-round-video"
    }
}

@AssistedInject
class PsstRoundVideoPresenter(
    private val fileLoader: PsstRoundVideoFileLoader,
    private val coordinator: PsstRoundVideoCoordinator,
    @Assisted private val content: TimelineItemVideoContent,
) : Presenter<PsstRoundVideoState> {
    @AssistedFactory
    fun interface Factory : TimelineItemPresenterFactory<TimelineItemVideoContent, PsstRoundVideoState> {
        override fun create(content: TimelineItemVideoContent): PsstRoundVideoPresenter
    }

    private val key = content.mediaSource.safeUrl
    private val phase = MutableStateFlow(PsstRoundVideoPhase.IDLE)
    private val file = MutableStateFlow<File?>(null)

    @Composable
    override fun present(): PsstRoundVideoState {
        val scope = rememberCoroutineScope()
        val phase by phase.collectAsState()
        val file by file.collectAsState()
        val playing by coordinator.playing.collectAsState()
        LaunchedEffect(playing) {
            // Another round video started: this one pauses.
            if (playing != key && this@PsstRoundVideoPresenter.phase.value == PsstRoundVideoPhase.PLAYING) {
                this@PsstRoundVideoPresenter.phase.value = PsstRoundVideoPhase.PAUSED
            }
        }

        fun handle(event: PsstRoundVideoEvent) {
            when (event) {
                PsstRoundVideoEvent.Tap -> {
                    val transition = PsstRoundVideoPlayback.onTap(this.phase.value, this.file.value != null)
                    this.phase.value = transition.phase
                    if (transition.phase == PsstRoundVideoPhase.PLAYING) coordinator.playing.value = key
                    if (transition.needsLoad) {
                        scope.launch {
                            fileLoader.load(content.mediaSource, content.mimeType, content.filename)
                                .onSuccess {
                                    this@PsstRoundVideoPresenter.file.value = it
                                    if (this@PsstRoundVideoPresenter.phase.value == PsstRoundVideoPhase.LOADING) {
                                        this@PsstRoundVideoPresenter.phase.value = PsstRoundVideoPhase.PLAYING
                                        coordinator.playing.value = key
                                    }
                                }
                                .onFailure { this@PsstRoundVideoPresenter.phase.value = PsstRoundVideoPhase.FAILED }
                        }
                    }
                }
                PsstRoundVideoEvent.Ended -> this.phase.value = PsstRoundVideoPhase.PAUSED
                PsstRoundVideoEvent.Stop -> {
                    if (this.phase.value != PsstRoundVideoPhase.FAILED) this.phase.value = PsstRoundVideoPhase.IDLE
                    coordinator.playing.compareAndSet(key, null)
                }
            }
        }

        return PsstRoundVideoState(phase = phase, file = file, eventSink = ::handle)
    }
}

@BindingContainer
@ContributesTo(RoomScope::class)
interface PsstRoundVideoPresenterBindingContainer {
    @Binds
    @IntoMap
    @TimelineItemEventContentKey(TimelineItemVideoContent::class)
    fun bindPsstRoundVideoPresenterFactory(factory: PsstRoundVideoPresenter.Factory): TimelineItemPresenterFactory<*, *>
}
