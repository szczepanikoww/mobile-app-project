package com.trainingapp.app.photos

import androidx.compose.ui.graphics.ImageBitmap
import com.trainingapp.data.remote.ApiClient
import com.trainingapp.data.remote.ApiHttpException
import com.trainingapp.domain.common.TimeSource
import com.trainingapp.domain.media.MediaRepository
import com.trainingapp.feature.workoutbuilder.media.loadLocalImage
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpMethod
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.decodeToImageBitmap
import pl.trainerapp.feature.chat.VideoThumbnailLoader

/**
 * Technique-video preview frames (docs/plans/client-technique-video.md §5.3), built like [RemoteProfilePhotos]:
 * the recording's own JPEG when the video is on this device (the client), otherwise `GET /v1/media/{id}/thumbnail`
 * with the signed-in user's token (the trainer). Loaded frames stay in memory; "none" (`404`) is remembered for
 * [noneRetryMs] because the client may still be uploading it; a failed load (offline) is not kept.
 */
class VideoThumbnails(
    private val media: MediaRepository,
    private val api: ApiClient?,
    private val time: TimeSource = TimeSource.System,
    private val noneRetryMs: Long = 60_000,
) : VideoThumbnailLoader {
    private val frames = mutableMapOf<String, ImageBitmap>()
    private val noneSince = mutableMapOf<String, Long>()
    private val lock = Mutex()

    override suspend fun load(mediaId: String): ImageBitmap? {
        lock.withLock {
            frames[mediaId]?.let { return it }
            noneSince[mediaId]?.let { if (time.nowEpochMs() - it < noneRetryMs) return null }
        }
        val local = runCatching { media.observe(mediaId).first()?.thumbnailPath }.getOrNull()?.let { loadLocalImage(it) }
        val frame = local ?: remote(mediaId) ?: return null
        lock.withLock { frames[mediaId] = frame }
        return frame
    }

    private suspend fun remote(mediaId: String): ImageBitmap? {
        val client = api ?: return null
        return try {
            val response = client.raw(HttpMethod.Get, "v1/media/$mediaId/thumbnail")
            if (response.status.isSuccess()) response.readRawBytes().decodeToImageBitmap() else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiHttpException) {
            if (e.status == 404) lock.withLock { noneSince[mediaId] = time.nowEpochMs() }
            null
        } catch (_: Exception) {
            null
        }
    }
}
