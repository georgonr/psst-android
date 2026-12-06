/*
 * PSST (R-2701): inline round video playback.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import com.google.common.truth.Truth.assertThat
import io.element.android.features.messages.impl.timeline.model.event.aTimelineItemVideoContent
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.tests.testutils.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

class PsstRoundVideoPlayerTest {
    @Test
    fun `tap transitions follow iOS PsstRoundVideoPlayback`() {
        assertThat(PsstRoundVideoPlayback.onTap(PsstRoundVideoPhase.IDLE, hasFile = false))
            .isEqualTo(PsstRoundVideoTransition(PsstRoundVideoPhase.LOADING, needsLoad = true))
        assertThat(PsstRoundVideoPlayback.onTap(PsstRoundVideoPhase.IDLE, hasFile = true))
            .isEqualTo(PsstRoundVideoTransition(PsstRoundVideoPhase.PLAYING, needsLoad = false))
        assertThat(PsstRoundVideoPlayback.onTap(PsstRoundVideoPhase.FAILED, hasFile = false))
            .isEqualTo(PsstRoundVideoTransition(PsstRoundVideoPhase.LOADING, needsLoad = true))
        assertThat(PsstRoundVideoPlayback.onTap(PsstRoundVideoPhase.LOADING, hasFile = false))
            .isEqualTo(PsstRoundVideoTransition(PsstRoundVideoPhase.LOADING, needsLoad = false))
        assertThat(PsstRoundVideoPlayback.onTap(PsstRoundVideoPhase.PLAYING, hasFile = true).phase).isEqualTo(PsstRoundVideoPhase.PAUSED)
        assertThat(PsstRoundVideoPlayback.onTap(PsstRoundVideoPhase.PAUSED, hasFile = true).phase).isEqualTo(PsstRoundVideoPhase.PLAYING)
    }

    @Test
    fun `progress and label`() {
        assertThat(PsstRoundVideoPlayback.progress(0, 0)).isEqualTo(0f)
        assertThat(PsstRoundVideoPlayback.progress(5_000, 10_000)).isEqualTo(0.5f)
        assertThat(PsstRoundVideoPlayback.progress(12_000, 10_000)).isEqualTo(1f)
        assertThat(PsstRoundVideoPlayback.label(PsstRoundVideoPhase.IDLE, 0, 65_000)).isEqualTo("1:05")
        assertThat(PsstRoundVideoPlayback.label(PsstRoundVideoPhase.PLAYING, 4_200, 10_000)).isEqualTo("0:06")
        assertThat(PsstRoundVideoPlayback.label(PsstRoundVideoPhase.PAUSED, 10_000, 10_000)).isEqualTo("0:00")
    }

    @Test
    fun `tap loads the file and plays, tap again pauses, end pauses, stop resets`() = runTest {
        val file = File("/tmp/round.mp4")
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val presenter = PsstRoundVideoPresenter(
            fileLoader = { _, _, _ ->
                loads++
                gate.await()
                Result.success(file)
            },
            coordinator = PsstRoundVideoCoordinator(),
            content = aTimelineItemVideoContent(mediaSource = MediaSource("mxc://server/a")),
        )
        presenter.test {
            val initial = awaitItem()
            assertThat(initial.phase).isEqualTo(PsstRoundVideoPhase.IDLE)
            initial.eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.LOADING)
            gate.complete(Unit)
            val playing = expectMostRecentPlaying()
            assertThat(playing.file).isEqualTo(file)
            playing.eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.PAUSED)
            playing.eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.PLAYING)
            playing.eventSink(PsstRoundVideoEvent.Ended)
            awaitPhase(PsstRoundVideoPhase.PAUSED)
            playing.eventSink(PsstRoundVideoEvent.Stop)
            awaitPhase(PsstRoundVideoPhase.IDLE)
            // The file is kept: playing again needs no new download.
            playing.eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.PLAYING)
            assertThat(loads).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a failed download shows the error and a tap retries`() = runTest {
        var attempts = 0
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val presenter = PsstRoundVideoPresenter(
            fileLoader = { _, _, _ ->
                gates[attempts++].await()
                Result.failure(IllegalStateException())
            },
            coordinator = PsstRoundVideoCoordinator(),
            content = aTimelineItemVideoContent(mediaSource = MediaSource("mxc://server/a")),
        )
        presenter.test {
            awaitItem().eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.LOADING)
            gates[0].complete(Unit)
            val failed = awaitPhase(PsstRoundVideoPhase.FAILED)
            failed.eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.LOADING)
            gates[1].complete(Unit)
            awaitPhase(PsstRoundVideoPhase.FAILED)
            assertThat(attempts).isEqualTo(2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `starting another round video pauses this one`() = runTest {
        val coordinator = PsstRoundVideoCoordinator()
        val presenter = PsstRoundVideoPresenter(
            fileLoader = { _, _, _ -> Result.success(File("/tmp/a.mp4")) },
            coordinator = coordinator,
            content = aTimelineItemVideoContent(mediaSource = MediaSource("mxc://server/a")),
        )
        presenter.test {
            awaitItem().eventSink(PsstRoundVideoEvent.Tap)
            val playing = expectMostRecentPlaying()
            assertThat(coordinator.playing.value).isEqualTo("mxc://server/a")
            coordinator.playing.value = "mxc://server/b"
            awaitPhase(PsstRoundVideoPhase.PAUSED)
            playing.eventSink(PsstRoundVideoEvent.Tap)
            awaitPhase(PsstRoundVideoPhase.PLAYING)
            assertThat(coordinator.playing.value).isEqualTo("mxc://server/a")
            cancelAndIgnoreRemainingEvents()
        }
    }

    private suspend fun app.cash.turbine.TurbineTestContext<PsstRoundVideoState>.awaitPhase(phase: PsstRoundVideoPhase): PsstRoundVideoState {
        while (true) {
            val item = awaitItem()
            if (item.phase == phase) return item
        }
    }

    private suspend fun app.cash.turbine.TurbineTestContext<PsstRoundVideoState>.expectMostRecentPlaying(): PsstRoundVideoState {
        while (true) {
            val item = awaitItem()
            if (item.phase == PsstRoundVideoPhase.PLAYING && item.file != null) return item
        }
    }
}
