/*
 * PSST (R-2612, L2-06): a round video message in the timeline — the encrypted thumbnail in a circle with the duration.
 * Other clients show the same event as a normal square video (plain m.video).
 *
 * PSST (R-2701): it plays inline (PsstRoundVideoPlayer): tap plays with sound, tap again pauses, a ring shows the
 * progress. The video is drawn into a TextureView, which (unlike a SurfaceView) is clipped to the circle. Without a
 * player state (previews) a tap still opens the media viewer as in 26.12.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrixmedia.api.MediaRequestData
import kotlinx.coroutines.delay
import java.io.File

private val DIAMETER = 220.dp

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PsstRoundVideoBubble(
    thumbnail: MediaRequestData,
    durationMs: Long,
    contentDescription: String,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    state: PsstRoundVideoState? = null,
) {
    var positionMs by remember { mutableLongStateOf(0L) }
    var playerDurationMs by remember { mutableLongStateOf(0L) }
    var firstFrameRendered by remember { mutableStateOf(false) }
    val totalMs = playerDurationMs.takeIf { it > 0 } ?: durationMs
    val phase = state?.phase ?: PsstRoundVideoPhase.IDLE
    val progress = PsstRoundVideoPlayback.progress(positionMs, totalMs)
    val label = PsstRoundVideoPlayback.label(phase, positionMs, totalMs)
    Box(
        modifier = modifier
            .size(DIAMETER)
            .drawWithContent {
                drawContent()
                if (progress > 0f && (phase == PsstRoundVideoPhase.PLAYING || phase == PsstRoundVideoPhase.PAUSED)) {
                    val stroke = 4.dp.toPx()
                    drawArc(
                        color = Color.White.copy(alpha = 0.9f),
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(stroke, stroke),
                        size = Size(size.width - 2 * stroke, size.height - 2 * stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            .clip(CircleShape)
            .background(Color.Black)
            .combinedClickable(
                onClick = { if (state != null) state.eventSink(PsstRoundVideoEvent.Tap) else onClick?.invoke() },
                onLongClick = onLongClick,
            )
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Button
                stateDescription = label
            },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        val file = state?.file
        if (state != null && file != null && (phase == PsstRoundVideoPhase.PLAYING || phase == PsstRoundVideoPhase.PAUSED)) {
            RoundVideoSurface(
                state = state,
                file = file,
                diameter = DIAMETER,
                onPosition = { position, duration ->
                    positionMs = position
                    if (duration > 0) playerDurationMs = duration
                },
                onFirstFrame = { firstFrameRendered = true },
                modifier = Modifier.matchParentSize(),
            )
            if (!firstFrameRendered) {
                AsyncImage(model = thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            }
        } else {
            LaunchedEffect(Unit) {
                firstFrameRendered = false
                positionMs = 0
            }
        }
        if (phase != PsstRoundVideoPhase.PLAYING) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0x59000000)),
                contentAlignment = Alignment.Center,
            ) {
                if (phase == PsstRoundVideoPhase.LOADING) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
                } else {
                    Image(
                        imageVector = if (phase == PsstRoundVideoPhase.FAILED) CompoundIcons.ErrorSolid() else CompoundIcons.PlaySolid(),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }
        Text(
            text = label,
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x99000000))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun RoundVideoSurface(
    state: PsstRoundVideoState,
    file: File,
    diameter: Dp,
    onPosition: (Long, Long) -> Unit,
    onFirstFrame: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val currentSink by rememberUpdatedState(state.eventSink)
    val currentOnFirstFrame by rememberUpdatedState(onFirstFrame)
    val currentOnPosition by rememberUpdatedState(onPosition)
    var aspect by remember { mutableFloatStateOf(1f) }
    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            repeatMode = Player.REPEAT_MODE_OFF
            prepare()
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    // As on iOS: rewind and pause at the end.
                    player.playWhenReady = false
                    player.seekTo(0)
                    currentOnPosition(0, player.duration)
                    currentSink(PsstRoundVideoEvent.Ended)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }

            override fun onRenderedFirstFrame() = currentOnFirstFrame()
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            currentSink(PsstRoundVideoEvent.Stop)
        }
    }
    val isPlaying = state.isPlaying
    LaunchedEffect(player, isPlaying) {
        player.playWhenReady = isPlaying
        while (isPlaying) {
            currentOnPosition(player.currentPosition, player.duration.coerceAtLeast(0))
            delay(50)
        }
        currentOnPosition(player.currentPosition, player.duration.coerceAtLeast(0))
    }
    // Centre-crop: the shorter side fills the circle.
    val (width, height) = if (aspect >= 1f) diameter * aspect to diameter else diameter to diameter / aspect
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { TextureView(it).also { view -> player.setVideoTextureView(view) } },
            update = { view -> player.setVideoTextureView(view) },
            modifier = Modifier.requiredSize(width, height),
        )
    }
}
