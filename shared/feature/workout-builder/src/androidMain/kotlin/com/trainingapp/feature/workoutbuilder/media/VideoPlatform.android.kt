package com.trainingapp.feature.workoutbuilder.media

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.trainingapp.contract.media.MediaKind
import com.trainingapp.domain.media.PickedVideo
import com.trainingapp.domain.media.VideoValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Videos live in app-private storage, so a queued upload survives the gallery file being deleted. */
private fun videoDir(context: Context) = File(context.filesDir, "videos").apply { mkdirs() }

@Composable
actual fun rememberVideoPicker(onResult: (VideoPickResult) -> Unit, kind: MediaKind): VideoPickerLauncher {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnResult by rememberUpdatedState(onResult)
    // Survives the activity being recreated while the camera app is open.
    var captureTarget by rememberSaveable { mutableStateOf<String?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) {
            currentOnResult(VideoPickResult.Cancelled)
        } else {
            scope.launch { currentOnResult(withContext(Dispatchers.IO) { importFromUri(context, uri, kind) }) }
        }
    }
    // CaptureVideo needs no CAMERA permission while the manifest does not declare it. Declaring CAMERA later (for
    // another feature) makes this launch throw SecurityException unless the permission is granted first.
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { saved ->
        val path = captureTarget
        captureTarget = null
        if (!saved || path == null) {
            path?.let { File(it).delete() }
            currentOnResult(VideoPickResult.Cancelled)
        } else {
            scope.launch { currentOnResult(withContext(Dispatchers.IO) { inspect(File(path), kind) }) }
        }
    }
    val canRecord = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

    return remember(pick, capture, canRecord, kind) {
        object : VideoPickerLauncher {
            override val canRecord: Boolean = canRecord

            override fun record() {
                val file = File(videoDir(context), "${UUID.randomUUID()}.mp4")
                captureTarget = file.absolutePath
                capture.launch(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
            }

            override fun pickFromGallery() {
                // MP4 only (decision V1): other formats are not offered.
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.SingleMimeType(MP4)))
            }
        }
    }
}

private const val MP4 = "video/mp4"

private fun importFromUri(context: Context, uri: Uri, kind: MediaKind): VideoPickResult = runCatching {
    val type = context.contentResolver.getType(uri) ?: MP4
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "mp4"
    val target = File(videoDir(context), "${UUID.randomUUID()}.$extension")
    context.contentResolver.openInputStream(uri).use { input ->
        requireNotNull(input)
        target.outputStream().use { input.copyTo(it) }
    }
    inspect(target, kind)
}.getOrDefault(VideoPickResult.Unreadable)

/**
 * Checks the real container (some cameras write 3GP whatever the name), size and duration, and writes a preview
 * frame. Deletes the copy if it breaks a rule.
 */
private fun inspect(file: File, kind: MediaKind): VideoPickResult {
    if (!file.exists()) return VideoPickResult.Unreadable
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val container = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.lowercase()
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        val video = PickedVideo(file.absolutePath, file.length(), duration, thumbnailPath = null, contentType = container.orEmpty())
        VideoValidator.validate(video, kind)?.let { problem ->
            file.delete()
            return VideoPickResult.Rejected(problem)
        }
        VideoPickResult.Picked(video.copy(thumbnailPath = runCatching { writeThumbnail(retriever, file, duration) }.getOrNull()?.absolutePath))
    } catch (e: RuntimeException) {
        file.delete()
        VideoPickResult.Unreadable
    } finally {
        retriever.release()
    }
}

/**
 * The trainer's preview of the video: a frame at about 1 s (the middle of a shorter clip; frame 0 is often black),
 * at most [THUMBNAIL_EDGE] px on the long side, JPEG, aiming at [THUMBNAIL_TARGET_BYTES]. `null` when there is no frame.
 */
private fun writeThumbnail(retriever: MediaMetadataRetriever, video: File, durationMs: Long?): File? {
    val atMs = if (durationMs != null && durationMs < 2_000) durationMs / 2 else 1_000L
    val frame = retriever.getFrameAtTime(atMs * 1_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: retriever.getFrameAtTime(0) ?: return null
    val scale = THUMBNAIL_EDGE.toFloat() / maxOf(frame.width, frame.height)
    val scaled = if (scale < 1f) {
        Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
    } else {
        frame
    }
    val out = File(video.parentFile, "${video.nameWithoutExtension}.jpg")
    for (quality in listOf(80, 65, 50)) {
        out.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        if (out.length() <= THUMBNAIL_TARGET_BYTES) break
    }
    if (scaled !== frame) scaled.recycle()
    frame.recycle()
    return out
}

private const val THUMBNAIL_EDGE = 480
private const val THUMBNAIL_TARGET_BYTES = 200L * 1024

@Composable
actual fun DemoVideoPlayer(url: String, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = modifier)
}

actual suspend fun loadLocalImage(path: String): ImageBitmap? = withContext(Dispatchers.IO) {
    BitmapFactory.decodeFile(path)?.asImageBitmap()
}
