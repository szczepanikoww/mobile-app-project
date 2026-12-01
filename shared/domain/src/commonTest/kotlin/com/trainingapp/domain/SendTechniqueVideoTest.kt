package com.trainingapp.domain

import com.trainingapp.domain.media.PickedVideo
import com.trainingapp.domain.media.VideoProblem
import com.trainingapp.domain.workout.CurrentClient
import com.trainingapp.domain.workout.SendTechniqueVideo
import com.trainingapp.domain.workout.TechniqueVideoContext
import com.trainingapp.domain.workout.TechniqueVideoOutbox
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SendTechniqueVideoTest {
    private val client = object : CurrentClient {
        override val clientId = "c1"
        override val firstName = "Kasia"
        override val trainerRelationshipId = "rel-1"
    }
    private val video = PickedVideo("/videos/a.mp4", sizeBytes = 5_000_000, durationMs = 12_000, thumbnailPath = "/videos/a.jpg")
    private val context = TechniqueVideoContext("w1", "squat", "Przysiad", setNumber = 2, setCount = 3, weightGrams = 90_000, reps = 5, setLogId = "s2")

    private class RecordingOutbox(var accept: Boolean = true) : TechniqueVideoOutbox {
        val posts = mutableListOf<Triple<String, String, TechniqueVideoContext>>()
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun send(relationshipId: String, mediaId: String, context: TechniqueVideoContext): Boolean {
            gate?.await()
            posts += Triple(relationshipId, mediaId, context)
            return accept
        }
    }

    @Test
    fun aRejectedVideoImportsNothingAndPostsNothing() = runTest {
        val media = FakeMediaRepository()
        val outbox = RecordingOutbox()
        val attached = mutableListOf<String>()
        val tooLong = SendTechniqueVideo(media, outbox, client)(video.copy(durationMs = 61_000), context) { attached += it }
        val mov = SendTechniqueVideo(media, outbox, client)(video.copy(contentType = "video/quicktime"), context) { attached += it }

        assertEquals(SendTechniqueVideo.Result.Rejected(VideoProblem.TOO_LONG), tooLong)
        assertEquals(SendTechniqueVideo.Result.Rejected(VideoProblem.UNSUPPORTED_FORMAT), mov)
        assertTrue(media.assets.value.isEmpty())
        assertTrue(attached.isEmpty())
        assertTrue(outbox.posts.isEmpty())
    }

    @Test
    fun aValidVideoIsLinkedToTheChosenSetAndPostedOnceWithItsSet() = runTest {
        val media = FakeMediaRepository()
        val outbox = RecordingOutbox()
        val attached = mutableListOf<String>()

        val result = SendTechniqueVideo(media, outbox, client)(video, context) { attached += it }

        val mediaId = media.assets.value.keys.single()
        assertEquals(SendTechniqueVideo.Result.Sent(mediaId), result)
        assertEquals(listOf(mediaId), attached)
        assertEquals(listOf(Triple("rel-1", mediaId, context)), outbox.posts)
        assertEquals("c1", media.assets.value.getValue(mediaId).ownerUserId)
    }

    @Test
    fun offlineIsQueuedNeverSent() = runTest {
        val media = FakeMediaRepository()
        val result = SendTechniqueVideo(media, RecordingOutbox(accept = false), client)(video, context) {}
        assertEquals(SendTechniqueVideo.Result.Queued(media.assets.value.keys.single()), result)
    }

    @Test
    fun aDoubleTapImportsAndPostsOnce() = runTest {
        val media = FakeMediaRepository()
        val outbox = RecordingOutbox().apply { gate = CompletableDeferred() }
        val send = SendTechniqueVideo(media, outbox, client)
        val first = async { send(video, context) {} }
        testScheduler.runCurrent()
        val second = send(video, context) {}
        outbox.gate!!.complete(Unit)

        assertEquals(SendTechniqueVideo.Result.Busy, second)
        assertTrue(first.await() is SendTechniqueVideo.Result.Sent)
        assertEquals(1, media.assets.value.size)
        assertEquals(1, outbox.posts.size)
    }
}
