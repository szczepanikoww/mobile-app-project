package com.trainingapp.contract.media

import kotlinx.serialization.Serializable

/**
 * Server-side state of an uploaded file (architecture section 9.3). Only [READY] media may be played;
 * the server checks the file during [PROCESSING]. [UPLOADING]: the server has not received the whole file yet (C3).
 */
@Serializable
enum class RemoteMediaState { UPLOADING, PROCESSING, READY, FAILED }

@Serializable
enum class MediaKind {
    /** The trainer's demo video of an exercise. */
    EXERCISE_DEMO,

    /** A client's video of their own set, sent to the trainer for review. Private to the relationship. */
    TECHNIQUE_VIDEO,
}

/** Limits for the trainer's demo video. The architecture proposes 60 s and 100 MB; the team still has to agree on them. */
object MediaLimits {
    const val DEMO_VIDEO_MAX_DURATION_MS = 60_000L
    const val DEMO_VIDEO_MAX_SIZE_BYTES = 100L * 1024 * 1024

    /** Technique videos use the same limits as demo videos (decision D5). */
    const val TECHNIQUE_VIDEO_MAX_DURATION_MS = DEMO_VIDEO_MAX_DURATION_MS
    const val TECHNIQUE_VIDEO_MAX_SIZE_BYTES = DEMO_VIDEO_MAX_SIZE_BYTES

    /**
     * Containers the apps offer and accept (decision V1, docs/plans/client-technique-video.md): MP4 only. The server
     * reads the duration of MP4 files; other formats are not offered by the pickers.
     */
    val allowedContentTypes: Set<String> = setOf("video/mp4")

    /** A video's preview frame (`PUT /v1/media/{id}/thumbnail`): one JPEG, at most this size. */
    const val MAX_THUMBNAIL_BYTES = 512L * 1024
    const val THUMBNAIL_CONTENT_TYPE = "image/jpeg"

    fun maxDurationMs(kind: MediaKind): Long = when (kind) {
        MediaKind.EXERCISE_DEMO -> DEMO_VIDEO_MAX_DURATION_MS
        MediaKind.TECHNIQUE_VIDEO -> TECHNIQUE_VIDEO_MAX_DURATION_MS
    }

    fun maxSizeBytes(kind: MediaKind): Long = when (kind) {
        MediaKind.EXERCISE_DEMO -> DEMO_VIDEO_MAX_SIZE_BYTES
        MediaKind.TECHNIQUE_VIDEO -> TECHNIQUE_VIDEO_MAX_SIZE_BYTES
    }
}

/** `POST /media/upload-sessions`: asks for a resumable upload to private storage. Idempotent by [mediaId]. */
@Serializable
data class CreateUploadSessionRequest(
    val mediaId: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    val contentType: String,
    /** The trainer–client relationship a private file belongs to; required for [MediaKind.TECHNIQUE_VIDEO] (G-11). */
    val relationshipId: String? = null,
)

/**
 * The answer to [CreateUploadSessionRequest]: a resumable (tus) upload URL and how many bytes the server already has.
 * Resume by sending the rest from [offset].
 */
@Serializable
data class UploadSessionDto(
    val mediaId: String,
    val uploadUrl: String,
    val offset: Long,
    val sizeBytes: Long,
    val state: RemoteMediaState,
)

@Serializable
data class MediaStatusDto(
    val mediaId: String,
    val state: RemoteMediaState,
    /** A short-lived signed playback URL, present only when [state] is [RemoteMediaState.READY]. */
    val playbackUrl: String? = null,
    /** The owner uploaded a preview frame: `GET /v1/media/{id}/thumbnail` returns it (same access as the video). */
    val hasThumbnail: Boolean = false,
)
