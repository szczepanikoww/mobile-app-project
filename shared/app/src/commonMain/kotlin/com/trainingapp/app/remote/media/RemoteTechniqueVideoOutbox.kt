package com.trainingapp.app.remote.media

import com.trainingapp.contract.api.ApiErrorCodes
import com.trainingapp.contract.chat.SendMessageRequest
import com.trainingapp.data.media.TechniquePost
import com.trainingapp.data.media.TechniquePostStore
import com.trainingapp.data.remote.ApiHttpException
import com.trainingapp.data.remote.ApiOfflineException
import com.trainingapp.domain.common.TimeSource
import com.trainingapp.domain.media.MediaAsset
import com.trainingapp.domain.media.MediaState
import com.trainingapp.domain.workout.TechniqueVideoContext
import com.trainingapp.domain.workout.TechniqueVideoOutbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.trainerapp.feature.chat.data.remote.ChatServerApi
import pl.trainerapp.feature.chat.data.remote.RemoteClientContext
import pl.trainerapp.feature.chat.data.remote.TechniqueCaption

/**
 * Posts a recorded technique video into the client's conversation with the trainer
 * (`POST /v1/conversations/{relationshipId}/messages` with `mediaId`, `workoutLogId`, `setLogId`), through a
 * persistent queue ([TechniquePostStore], docs/plans/client-technique-video.md §4.3).
 *
 * - [send] stores the post first, then tries at once. The message id is the media id, so every retry (also after
 *   process death) is the same message and never a duplicate.
 * - The server accepts the message only after it knows the media (the upload session exists), moments after the
 *   import: a `409 DEPENDENCY_MISSING` is retried for a few seconds, then left to [drain].
 * - [drain] sends what is due. [start] runs it on app start, when the network returns, when a queued video's upload
 *   moves on (the media is then on the server) and every [pollMs] while online (respecting the back-off).
 * - The exercise and set also travel as the first line of the text ([TechniqueCaption]) for the current readers.
 */
class RemoteTechniqueVideoOutbox(
    private val api: ChatServerApi,
    private val clientContext: RemoteClientContext,
    private val store: TechniquePostStore,
    private val time: TimeSource = TimeSource.System,
    private val dependencyRetryDelaysMs: List<Long> = listOf(500, 1_000, 2_000, 3_000),
    private val backoffMs: List<Long> = listOf(5_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000),
    private val pollMs: Long = 30_000,
) : TechniqueVideoOutbox {

    private enum class Outcome { Sent, Retry, WaitForMedia, Refused }

    private val lock = Mutex()

    override suspend fun send(relationshipId: String, mediaId: String, context: TechniqueVideoContext): Boolean {
        val caption = TechniqueCaption.format(context.exerciseName, context.setNumber, context.setCount, context.weightGrams, context.reps)
        store.enqueue(mediaId, relationshipId, caption, context.workoutLogId, context.setLogId)
        return lock.withLock {
            val post = store.get(mediaId) ?: return@withLock false
            when (post.state) {
                TechniquePost.State.SENT -> return@withLock true
                TechniquePost.State.REFUSED -> return@withLock false
                TechniquePost.State.PENDING -> Unit
            }
            var outcome = attempt(post)
            for (pause in dependencyRetryDelaysMs) {
                if (outcome != Outcome.WaitForMedia) break
                delay(pause)
                outcome = attempt(post)
            }
            settle(post, outcome)
        }
    }

    /** Sends every pending post; with [force] also those still in their back-off pause. */
    suspend fun drain(force: Boolean = false) = lock.withLock {
        val now = time.nowEpochMs()
        for (post in store.pending()) {
            if (!force && post.nextAttemptAtEpochMs > now) continue
            settle(post, attempt(post))
        }
    }

    /** Keeps the queue moving for the app's lifetime (see the class comment). */
    fun start(scope: CoroutineScope, online: StateFlow<Boolean>, media: Flow<Map<String, MediaAsset>>) {
        scope.launch { online.filter { it }.collect { runCatching { drain(force = true) } } }
        scope.launch {
            // A queued video's upload moved on (the server now has the media): try its post again right away.
            media.map { assets -> assets.values.filter { it.state == MediaState.PROCESSING || it.state == MediaState.READY }.map { it.id }.toSet() }
                .distinctUntilChanged()
                .collect { if (online.value) runCatching { drain(force = true) } }
        }
        scope.launch {
            while (true) {
                delay(pollMs)
                if (online.value) runCatching { drain() }
            }
        }
    }

    /** True when the server accepted the message. */
    private suspend fun settle(post: TechniquePost, outcome: Outcome): Boolean = when (outcome) {
        Outcome.Sent -> {
            store.markSent(post.mediaId)
            true
        }
        Outcome.Refused -> {
            store.markRefused(post.mediaId)
            false
        }
        Outcome.Retry, Outcome.WaitForMedia -> {
            val pause = backoffMs[post.attempts.coerceAtMost(backoffMs.lastIndex)]
            val relationship = clientContext.relationshipId ?: post.relationshipId
            store.recordAttempt(post.mediaId, post.attempts + 1, time.nowEpochMs() + pause, relationship)
            false
        }
    }

    private suspend fun attempt(post: TechniquePost): Outcome {
        val relationship = try {
            clientContext.ensure()?.relationshipId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: post.relationshipId.takeIf { it.isNotBlank() } ?: return Outcome.Retry
        return try {
            api.send(
                relationship,
                SendMessageRequest(id = post.mediaId, text = post.caption, mediaId = post.mediaId, workoutLogId = post.workoutLogId, setLogId = post.setLogId),
            )
            Outcome.Sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiHttpException) {
            when {
                e.status == 409 && e.code == ApiErrorCodes.DEPENDENCY_MISSING -> Outcome.WaitForMedia
                e.status == 401 || e.status == 408 || e.status == 429 || e.status >= 500 -> Outcome.Retry
                else -> Outcome.Refused
            }
        } catch (e: ApiOfflineException) {
            Outcome.Retry
        } catch (e: Exception) {
            Outcome.Retry
        }
    }
}
