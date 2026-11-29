/*
 * PSST (R-2612, L2-06): record a round video message — front camera (CameraX), hold to record (max 60 s, < 0.5 s is
 * discarded), then cut to a centred 384×384 square, H.264 ~1 Mb/s + AAC (Media3 Transformer), JPEG thumbnail, preview
 * and send as a standard encrypted m.video with info.circle + "eu.macet.psst.round_video": true (as iOS).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.DefaultPsstL2bService
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.media.ThumbnailInfo
import io.element.android.libraries.matrix.api.media.VideoInfo
import io.element.android.libraries.psstl2b.content.PsstRoundVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Date
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import timber.log.Timber

private data class RoundVideoFile(val video: File, val thumbnail: File, val durationMs: Long)

private sealed interface RecorderPhase {
    data object Ready : RecorderPhase
    data object Recording : RecorderPhase
    data object Processing : RecorderPhase
    data class Preview(val file: RoundVideoFile) : RecorderPhase
    data class Failed(val message: String) : RecorderPhase
}

@Composable
internal fun RoundVideoScreen(service: DefaultPsstL2bService, roomId: RoomId, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(hasPermissions(context)) }
    var phase by remember { mutableStateOf<RecorderPhase>(RecorderPhase.Ready) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var sending by remember { mutableStateOf(false) }
    val videoCapture = remember {
        VideoCapture.Builder(Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.SD, FallbackStrategy.higherQualityOrLowerThan(Quality.SD))).build())
            .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY) // selfie view, as on iOS
            .build()
    }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var startedAt by remember { mutableLongStateOf(0L) }
    val failedText = stringResource(R.string.psst_l2_round_video_failed)
    val tooLargeText = stringResource(R.string.psst_l2_round_video_too_large)
    val sendFailedText = stringResource(R.string.psst_l2_round_video_send_failed)
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasPermissions(context)
    }
    LaunchedEffect(Unit) { if (!granted) permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }

    fun stop() {
        recording?.stop()
        recording = null
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (phase != RecorderPhase.Ready) return
        val raw = File(File(context.cacheDir, "psst-round").apply { mkdirs() }, "capture-${System.currentTimeMillis()}.mp4")
        startedAt = System.currentTimeMillis()
        phase = RecorderPhase.Recording
        recording = videoCapture.output.prepareRecording(context, FileOutputOptions.Builder(raw).build())
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(context)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    val length = System.currentTimeMillis() - startedAt
                    if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED) {
                        raw.delete()
                        phase = if (length < PsstRoundVideo.MIN_DURATION_MS) RecorderPhase.Ready else RecorderPhase.Failed(failedText)
                    } else if (length < PsstRoundVideo.MIN_DURATION_MS) {
                        raw.delete() // an accidental tap: no empty messages
                        phase = RecorderPhase.Ready
                    } else {
                        phase = RecorderPhase.Processing
                        scope.launch {
                            phase = runCatching { RecorderPhase.Preview(encode(context, raw)) }.getOrElse { RecorderPhase.Failed(failedText) }
                            raw.delete()
                        }
                    }
                }
            }
    }

    LaunchedEffect(phase) {
        elapsed = 0
        while (phase == RecorderPhase.Recording) {
            elapsed = System.currentTimeMillis() - startedAt
            if (elapsed >= PsstRoundVideo.MAX_DURATION_MS) stop()
            delay(100)
        }
    }

    fun send(file: RoundVideoFile) {
        sending = true
        scope.launch {
            val maxUpload = service.client.getMaxFileUploadSize().getOrNull()
            if (!PsstRoundVideo.fits(file.video.length(), maxUpload)) {
                sending = false
                phase = RecorderPhase.Failed(tooLargeText)
                return@launch
            }
            val ok = runCatching {
                val room = service.client.getJoinedRoom(roomId) ?: error("room")
                try {
                    room.liveTimeline.sendVideo(
                        file = file.video,
                        thumbnailFile = file.thumbnail,
                        videoInfo = VideoInfo(
                            duration = file.durationMs.milliseconds,
                            height = PsstRoundVideo.SIDE.toLong(),
                            width = PsstRoundVideo.SIDE.toLong(),
                            mimetype = PsstRoundVideo.MIME_TYPE,
                            size = file.video.length(),
                            thumbnailInfo = ThumbnailInfo(PsstRoundVideo.SIDE.toLong(), PsstRoundVideo.SIDE.toLong(), PsstRoundVideo.THUMBNAIL_MIME_TYPE, file.thumbnail.length()),
                            thumbnailSource = null,
                            blurhash = null,
                            circle = true,
                        ),
                        caption = null,
                        formattedCaption = null,
                        inReplyToEventId = null,
                    ).getOrThrow().await().getOrThrow()
                } finally {
                    room.destroy()
                }
            }.isSuccess
            sending = false
            if (ok) onClose() else phase = RecorderPhase.Failed(sendFailedText)
        }
    }

    PsstScreenScaffold(title = stringResource(R.string.psst_l2_round_video), onClose = onClose) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val circle = Modifier.size(280.dp).clip(CircleShape).background(Color.Black)
            when (val p = phase) {
                is RecorderPhase.Preview -> AndroidView(
                    modifier = circle,
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoURI(Uri.fromFile(p.file.video))
                            setOnPreparedListener { it.isLooping = true; start() }
                        }
                    },
                )
                else -> if (granted) {
                    CameraPreview(lifecycleOwner, videoCapture, circle, onError = { phase = RecorderPhase.Failed(failedText) })
                } else {
                    Text(stringResource(R.string.psst_l2_round_video_permission_denied), modifier = Modifier.padding(24.dp))
                }
            }
            if (phase == RecorderPhase.Processing) CircularProgressIndicator()
        }
        val statusText = when (val p = phase) {
            RecorderPhase.Ready -> stringResource(R.string.psst_l2_round_video_hold_hint, (PsstRoundVideo.MAX_DURATION_MS / 1000).toInt())
            RecorderPhase.Recording -> stringResource(R.string.psst_l2_round_video_recording, clock(elapsed), clock(PsstRoundVideo.MAX_DURATION_MS))
            RecorderPhase.Processing -> stringResource(R.string.psst_l2_round_video_processing)
            is RecorderPhase.Preview -> stringResource(R.string.psst_l2_round_video_preview, clock(p.file.durationMs))
            is RecorderPhase.Failed -> p.message
        }
        Text(statusText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
        when (val p = phase) {
            is RecorderPhase.Preview -> Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { phase = RecorderPhase.Ready }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.psst_l2_round_video_retake)) }
                Button(onClick = { send(p.file) }, enabled = !sending, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.psst_l2_send)) }
            }
            is RecorderPhase.Failed -> OutlinedButton(onClick = { phase = RecorderPhase.Ready }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(stringResource(R.string.psst_l2_round_video_retake))
            }
            else -> if (granted) {
                val description = stringResource(R.string.psst_l2_round_video_record_a11y)
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 16.dp)
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(if (phase == RecorderPhase.Recording) Color(0xFFB00020) else Color(0xFFE53935))
                        .semantics { contentDescription = description }
                        .pointerInput(Unit) {
                            detectTapGestures(onPress = {
                                start()
                                tryAwaitRelease()
                                stop()
                            })
                        }
                )
            }
        }
    }
}

@Composable
private fun CameraPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    videoCapture: VideoCapture<Recorder>,
    modifier: Modifier,
    onError: () -> Unit,
) {
    val context = LocalContext.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            runCatching {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                provider.unbindAll()
                // PSST (R-2612): selfie camera as on iOS; a device without one records with the back camera.
                val camera = if (provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                provider.bindToLifecycle(lifecycleOwner, camera, preview, videoCapture)
            }.onFailure {
                Timber.e(it, "PSST: camera for the round video not available")
                onError()
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose { runCatching { providerFuture.get().unbindAll() } }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

private fun hasPermissions(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun clock(ms: Long): String {
    val seconds = (ms / 1000).toInt()
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** Centred 384×384 crop, H.264 1 Mb/s + AAC, max 60 s; plus a 384×384 JPEG thumbnail of the first frame. */
@androidx.annotation.OptIn(UnstableApi::class)
private suspend fun encode(context: Context, raw: File): RoundVideoFile {
    val output = File(raw.parentFile, PsstRoundVideo.filename(Date()))
    output.delete()
    withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(PsstRoundVideo.VIDEO_BIT_RATE).build())
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (continuation.isActive) continuation.resume(Unit)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (continuation.isActive) continuation.resumeWith(Result.failure(exportException))
                    }
                })
                .build()
            val item = EditedMediaItem.Builder(
                MediaItem.Builder().setUri(Uri.fromFile(raw))
                    .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(PsstRoundVideo.MAX_DURATION_MS).build())
                    .build()
            )
                .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(PsstRoundVideo.SIDE, PsstRoundVideo.SIDE, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))))
                .build()
            transformer.start(item, output.absolutePath)
            continuation.invokeOnCancellation { transformer.cancel() }
        }
    }
    return withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(output.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = retriever.getFrameAtTime(0) ?: error("no frame")
            val square = Bitmap.createScaledBitmap(frame, PsstRoundVideo.SIDE, PsstRoundVideo.SIDE, true)
            val thumbnail = File(output.parentFile, output.nameWithoutExtension + "-thumb.jpg")
            FileOutputStream(thumbnail).use { square.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            RoundVideoFile(output, thumbnail, duration)
        } finally {
            retriever.release()
        }
    }
}
