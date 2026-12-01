package pl.trainerapp.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.time.Instant

/**
 * A technique video's preview frame (docs/plans/client-technique-video.md §5.3): the client's local file when it is on
 * this device, otherwise `GET /v1/media/{id}/thumbnail`. `null` when there is none (the card shows its placeholder).
 * Thumbnails are private: never logged or put in a public URL.
 */
fun interface VideoThumbnailLoader {
    suspend fun load(mediaId: String): ImageBitmap?
}

/** Supplied by the app; `null` in previews and tests, so screens show the placeholder. */
val LocalVideoThumbnails = staticCompositionLocalOf<VideoThumbnailLoader?> { null }

/** The preview frame of [mediaId], loaded once per id; `null` while loading or when there is none. */
@Composable
fun rememberVideoThumbnail(mediaId: String?): ImageBitmap? {
    val loader = LocalVideoThumbnails.current
    val image by produceState<ImageBitmap?>(null, mediaId, loader) {
        value = if (mediaId != null && loader != null) runCatching { loader.load(mediaId) }.getOrNull() else null
    }
    return image
}

/**
 * What the trainer's workout history knows about a set's video (§5.2). The review screen shows the player with this
 * context when the video's chat message cannot be found (not posted yet, or older than the scanned pages).
 */
data class VideoOpenContext(
    val clientName: String,
    val exerciseName: String,
    val setNumber: Int,
    val setCount: Int,
    val weightGrams: Int? = null,
    val reps: Int? = null,
    /** When the workout started; shown as the date. */
    val at: Instant? = null,
)
