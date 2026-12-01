package com.trainingapp.domain.workout

import com.trainingapp.contract.media.MediaKind
import com.trainingapp.domain.media.MediaRepository
import com.trainingapp.domain.media.PickedVideo
import com.trainingapp.domain.media.VideoProblem
import com.trainingapp.domain.media.VideoValidator
import kotlinx.coroutines.sync.Mutex

/**
 * A1 "+ Dodaj nagranie" (docs/plans/client-technique-video.md §4.2): validates a picked technique video, imports it
 * (persistent upload job), links it to the chosen set and hands the chat post to the [outbox].
 *
 * The set link goes through [invoke]'s `attach` so the live-workout screen stays the only writer of its workout log
 * (it saves every change in order). The result is [Result.Sent] only when the server accepted the chat message;
 * anything still waiting (offline, upload running, no relationship known yet) is [Result.Queued], never "sent".
 */
class SendTechniqueVideo(
    private val media: MediaRepository,
    private val outbox: TechniqueVideoOutbox,
    private val client: CurrentClient,
) {
    sealed interface Result {
        /** The server accepted the chat message. */
        data class Sent(val mediaId: String) : Result

        /** Stored on this device and linked to the set; the upload and/or the chat post finish later. */
        data class Queued(val mediaId: String) : Result

        /** Breaks a limit or is not MP4; nothing was imported. */
        data class Rejected(val problem: VideoProblem) : Result

        /** Another video is being added right now (a double tap); this one was ignored. */
        data object Busy : Result
    }

    private val running = Mutex()

    /**
     * [context] names the workout, exercise and set ([TechniqueVideoContext.setLogId] is required). [attach] stores
     * the new media id on that set; it runs before the chat post, so the link survives even if posting fails.
     */
    suspend operator fun invoke(video: PickedVideo, context: TechniqueVideoContext, attach: suspend (mediaId: String) -> Unit): Result {
        requireNotNull(context.setLogId) { "a technique video belongs to a set" }
        VideoValidator.validate(video, MediaKind.TECHNIQUE_VIDEO)?.let { return Result.Rejected(it) }
        if (!running.tryLock()) return Result.Busy
        try {
            val asset = media.import(video, MediaKind.TECHNIQUE_VIDEO, ownerUserId = client.clientId)
            attach(asset.id)
            val sent = outbox.send(client.trainerRelationshipId, asset.id, context)
            return if (sent) Result.Sent(asset.id) else Result.Queued(asset.id)
        } finally {
            running.unlock()
        }
    }
}
