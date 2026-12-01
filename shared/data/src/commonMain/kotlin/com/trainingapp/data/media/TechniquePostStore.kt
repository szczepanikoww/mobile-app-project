package com.trainingapp.data.media

import com.trainingapp.data.db.TrainingDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** A technique video's chat message waiting on this device (docs/plans/client-technique-video.md §4.3). */
data class TechniquePost(
    /** Also the message id, so a retry is always the same message. */
    val mediaId: String,
    /** Blank while the client's trainer relationship is not known yet. */
    val relationshipId: String,
    /** First line "Martwy ciąg · seria 3/4 · 110 kg × 5" (TechniqueCaption). */
    val caption: String,
    val workoutLogId: String?,
    val setLogId: String?,
    val state: State,
    val attempts: Int,
    val nextAttemptAtEpochMs: Long,
) {
    enum class State { PENDING, SENT, REFUSED }
}

/**
 * The persistent queue of technique-video chat posts. A post is written before the first attempt, so a video recorded
 * offline is still posted after the app is killed. The sender lives in the app module (it needs the chat API).
 */
class TechniquePostStore(private val db: TrainingDatabase, private val io: CoroutineDispatcher) {
    private val queries get() = db.mediaQueries

    /** Stores the post once; a second call for the same media keeps the first. */
    suspend fun enqueue(mediaId: String, relationshipId: String, caption: String, workoutLogId: String?, setLogId: String?) = withContext(io) {
        queries.insertTechniquePost(mediaId, relationshipId, caption, workoutLogId, setLogId)
    }

    suspend fun get(mediaId: String): TechniquePost? = withContext(io) { queries.selectTechniquePost(mediaId).executeAsOneOrNull()?.toPost() }

    /** Posts still to send, the earliest due first. */
    suspend fun pending(): List<TechniquePost> = withContext(io) { queries.selectPendingTechniquePosts().executeAsList().map { it.toPost() } }

    suspend fun markSent(mediaId: String) = withContext(io) { queries.updateTechniquePostState(TechniquePost.State.SENT.name, mediaId) }

    suspend fun markRefused(mediaId: String) = withContext(io) { queries.updateTechniquePostState(TechniquePost.State.REFUSED.name, mediaId) }

    /** Another failed attempt: when to try again, and the relationship if it became known. */
    suspend fun recordAttempt(mediaId: String, attempts: Int, nextAttemptAtEpochMs: Long, relationshipId: String) = withContext(io) {
        queries.updateTechniquePostAttempt(attempts.toLong(), nextAttemptAtEpochMs, relationshipId, mediaId)
    }

    private fun com.trainingapp.data.db.Technique_post.toPost() = TechniquePost(
        mediaId = media_id,
        relationshipId = relationship_id,
        caption = caption,
        workoutLogId = workout_log_id,
        setLogId = set_log_id,
        state = runCatching { TechniquePost.State.valueOf(state) }.getOrDefault(TechniquePost.State.PENDING),
        attempts = attempts.toInt(),
        nextAttemptAtEpochMs = next_attempt_at,
    )
}
