package com.trainingapp.data

import app.cash.sqldelight.db.SqlDriver
import com.trainingapp.contract.media.CreateUploadSessionRequest
import com.trainingapp.contract.media.MediaKind
import com.trainingapp.contract.media.MediaStatusDto
import com.trainingapp.contract.media.RemoteMediaState
import com.trainingapp.data.db.createTrainingDatabase
import com.trainingapp.data.media.LocalMediaRepository
import com.trainingapp.data.media.MediaRemoteDataSource
import com.trainingapp.data.media.TechniquePost
import com.trainingapp.data.media.TechniquePostStore
import com.trainingapp.data.media.ThumbnailResult
import com.trainingapp.data.media.UploadResult
import com.trainingapp.domain.media.MediaState
import com.trainingapp.domain.media.PickedVideo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Technique videos on the device (docs/plans/client-technique-video.md §4.3, §4.6): the chat post queue and the thumbnail step. */
class TechniqueVideoPersistenceTest {
    private val network = TestNetwork()
    private val video = PickedVideo("/data/videos/squat.mp4", sizeBytes = 3_000_000, durationMs = 20_000, thumbnailPath = "/data/videos/squat.jpg")

    /** Uploads at once and is READY; the thumbnail answer is scripted. */
    private class ScriptedRemote(var thumbnail: ThumbnailResult) : MediaRemoteDataSource {
        val thumbnails = mutableListOf<String>()
        override suspend fun upload(request: CreateUploadSessionRequest, localPath: String, onProgress: suspend (Float) -> Unit) = UploadResult.Uploaded
        override suspend fun status(mediaId: String) = MediaStatusDto(mediaId, RemoteMediaState.READY, playbackUrl = "https://media/$mediaId")
        override suspend fun uploadThumbnail(mediaId: String, kind: MediaKind, jpegPath: String): ThumbnailResult {
            thumbnails += "$mediaId:$jpegPath:$thumbnail"
            return thumbnail
        }
    }

    private suspend fun TestScope.withRepository(driver: SqlDriver, remote: MediaRemoteDataSource, block: suspend (LocalMediaRepository) -> Unit) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        try {
            block(LocalMediaRepository(createTrainingDatabase(driver), remote, network, trainer, TestIds("media"), TestClock(), scope, dispatcher))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aFailedThumbnailLeavesTheVideoReadyAndIsRetriedAfterRestart() = runTest {
        val file = Files.createTempFile("media", ".db").toFile().apply { delete(); deleteOnExit() }
        val remote = ScriptedRemote(ThumbnailResult.Interrupted)
        lateinit var mediaId: String
        withRepository(fileDriver(file), remote) { repository ->
            mediaId = repository.import(video, MediaKind.TECHNIQUE_VIDEO, ownerUserId = "c1").id
            advanceUntilIdle()
            assertEquals(MediaState.READY, repository.observe(mediaId).first()!!.state)
        }
        assertTrue(remote.thumbnails.isNotEmpty())
        assertTrue(remote.thumbnails.all { it == "$mediaId:/data/videos/squat.jpg:Interrupted" })

        // The process died; the next start sends the frame and then never again.
        remote.thumbnail = ThumbnailResult.Uploaded
        withRepository(fileDriver(file), remote) { repository ->
            repository.uploadPending()
            advanceUntilIdle()
            repository.uploadPending()
            advanceUntilIdle()
            assertEquals(MediaState.READY, repository.observe(mediaId).first()!!.state)
        }
        assertEquals(1, remote.thumbnails.count { it == "$mediaId:/data/videos/squat.jpg:Uploaded" })
    }

    @Test
    fun aThumbnailTheServerDoesNotTakeIsNotSentAgain() = runTest {
        val remote = ScriptedRemote(ThumbnailResult.NotSent)
        withRepository(memoryDriver(), remote) { repository ->
            repository.import(video, MediaKind.TECHNIQUE_VIDEO, ownerUserId = "c1")
            advanceUntilIdle()
            repository.uploadPending()
            advanceUntilIdle()
        }
        assertEquals(1, remote.thumbnails.size)
    }

    @Test
    fun aQueuedPostSurvivesRecreatingTheStoreAndIsStoredOnce() = runTest {
        val file = Files.createTempFile("posts", ".db").toFile().apply { delete(); deleteOnExit() }
        val dispatcher = StandardTestDispatcher(testScheduler)
        TechniquePostStore(createTrainingDatabase(fileDriver(file)), dispatcher).apply {
            enqueue("m1", "", "Przysiad · seria 2/3", "w1", "s2")
            // A second enqueue of the same media keeps the first post.
            enqueue("m1", "rel-9", "other", null, null)
        }

        val store = TechniquePostStore(createTrainingDatabase(fileDriver(file)), dispatcher)
        val post = store.pending().single()
        assertEquals(TechniquePost("m1", "", "Przysiad · seria 2/3", "w1", "s2", TechniquePost.State.PENDING, 0, 0), post)

        store.recordAttempt("m1", attempts = 1, nextAttemptAtEpochMs = 5_000, relationshipId = "rel-1")
        assertEquals("rel-1", store.get("m1")!!.relationshipId)
        store.markSent("m1")
        assertTrue(store.pending().isEmpty())
        assertEquals(TechniquePost.State.SENT, store.get("m1")!!.state)
    }
}
