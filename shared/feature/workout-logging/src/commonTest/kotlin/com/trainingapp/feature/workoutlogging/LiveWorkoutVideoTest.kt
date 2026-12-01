package com.trainingapp.feature.workoutlogging

import androidx.lifecycle.ViewModelStore
import com.trainingapp.contract.exercise.SetType
import com.trainingapp.contract.media.MediaKind
import com.trainingapp.contract.plan.PlanBodyDto
import com.trainingapp.contract.plan.PlanDayDto
import com.trainingapp.contract.plan.PlanVersionDto
import com.trainingapp.contract.plan.PlannedExerciseDto
import com.trainingapp.contract.plan.PlannedSetDto
import com.trainingapp.domain.media.MediaAsset
import com.trainingapp.domain.media.MediaRepository
import com.trainingapp.domain.media.MediaState
import com.trainingapp.domain.media.PickedVideo
import com.trainingapp.domain.media.VideoProblem
import com.trainingapp.domain.workout.CurrentClient
import com.trainingapp.domain.workout.TechniqueVideoContext
import com.trainingapp.domain.workout.TechniqueVideoOutbox
import com.trainingapp.domain.workout.TodayWorkout
import com.trainingapp.domain.workout.TodayWorkoutSource
import com.trainingapp.feature.workoutbuilder.media.VideoPickResult
import com.trainingapp.feature.workoutlogging.logger.LiveDialog
import com.trainingapp.feature.workoutlogging.logger.LiveMessage
import com.trainingapp.feature.workoutlogging.logger.LiveWorkoutEvent
import com.trainingapp.feature.workoutlogging.logger.LiveWorkoutViewModel
import com.trainingapp.feature.workoutlogging.logger.VideoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A1 "+ Dodaj nagranie" (docs/plans/client-technique-video.md §4.1, §4.2). */
class LiveWorkoutVideoTest {
    private val stores = mutableListOf<ViewModelStore>()
    private val day = PlanDayDto(
        "d1", "Pull A",
        listOf(
            PlannedExerciseDto(
                "pe1", "deadlift", restSeconds = 60,
                sets = listOf(
                    PlannedSetDto("s1", SetType.WORKING, 5, 5, 100_000),
                    PlannedSetDto("s2", SetType.WORKING, 5, 5, 100_000),
                    PlannedSetDto("s3", SetType.WORKING, 5, 5, 100_000),
                ),
            ),
        ),
    )
    private val today = TodayWorkoutSource { TodayWorkout(PlanVersionDto("v1", "t1", 1, 0, body = PlanBodyDto("Plan", listOf(day))), "d1") }
    private val video = PickedVideo("/videos/v.mp4", sizeBytes = 2_000_000, durationMs = 15_000, thumbnailPath = null)

    private class Media : MediaRepository {
        val assets = MutableStateFlow<Map<String, MediaAsset>>(emptyMap())
        override fun observe(id: String) = assets.map { it[id] }
        override fun observeAll() = assets
        override suspend fun import(video: PickedVideo, kind: MediaKind, ownerUserId: String?): MediaAsset {
            val asset = MediaAsset("m${assets.value.size + 1}", ownerUserId.orEmpty(), kind, video.localPath, null, video.durationMs, video.sizeBytes, MediaState.QUEUED, 0f, null, 0)
            assets.value += asset.id to asset
            return asset
        }
        override suspend fun retry(id: String) = Unit
        override suspend fun uploadPending() = Unit
    }

    private class Outbox(val accept: Boolean) : TechniqueVideoOutbox {
        val posts = mutableListOf<TechniqueVideoContext>()
        override suspend fun send(relationshipId: String, mediaId: String, context: TechniqueVideoContext): Boolean {
            posts += context
            return accept
        }
    }

    @BeforeTest fun before() = Dispatchers.setMain(StandardTestDispatcher())
    @AfterTest fun after() { stores.forEach { it.clear() }; Dispatchers.resetMain() }

    private fun live(media: MediaRepository = Media(), outbox: TechniqueVideoOutbox = Outbox(true), client: CurrentClient = TestClient) =
        LiveWorkoutViewModel(FakeWorkouts(), today, NoExercises, media, outbox, client, FakeNotifier(), FakeClock(1_000_000), FakeIds(), Polish)
            .also { vm -> stores += ViewModelStore().also { it.put("live", vm) } }

    private fun LiveWorkoutViewModel.sets() = state.value.log!!.allSets

    @Test
    fun theSheetPreselectsTheLastTickedSetElseTheCurrentOne() = runTest {
        val vm = live()
        advanceUntilIdle()
        vm.start()
        vm.onAddVideoClick()
        assertEquals(vm.sets()[0].id, (vm.state.value.dialog as LiveDialog.AddVideo).setId)

        vm.dismissDialog()
        vm.onToggleSet(vm.sets()[0].id)
        vm.onToggleSet(vm.sets()[1].id)
        vm.onAddVideoClick()
        assertEquals(vm.sets()[1].id, (vm.state.value.dialog as LiveDialog.AddVideo).setId)
    }

    @Test
    fun theVideoGoesToTheChosenSetAndIsPostedWithIt() = runTest {
        val outbox = Outbox(accept = true)
        val vm = live(outbox = outbox)
        advanceUntilIdle()
        vm.start()
        val third = vm.sets()[2].id
        vm.onAddVideoClick()
        vm.onVideoTargetSet(third)
        vm.onVideoSourceClick(VideoSource.Gallery)
        assertEquals(LiveWorkoutEvent.PickVideo(VideoSource.Gallery), vm.events.first())
        assertNull(vm.state.value.dialog)

        vm.onVideoPicked(VideoPickResult.Picked(video))
        advanceUntilIdle()

        assertEquals("m1", vm.state.value.log!!.set(third)!!.techniqueMediaId)
        assertTrue(vm.sets().filter { it.id != third }.all { it.techniqueMediaId == null })
        val context = outbox.posts.single()
        assertEquals(third, context.setLogId)
        assertEquals(3, context.setNumber)
        assertEquals(3, context.setCount)
        assertEquals(LiveMessage.VideoSent, vm.state.value.message)
    }

    @Test
    fun offlineTheVideoIsQueuedNeverSent() = runTest {
        val vm = live(outbox = Outbox(accept = false))
        advanceUntilIdle()
        vm.start()
        vm.onAddVideoClick()
        vm.onVideoSourceClick(VideoSource.Camera)
        vm.onVideoPicked(VideoPickResult.Picked(video))
        advanceUntilIdle()
        assertEquals(LiveMessage.VideoQueued, vm.state.value.message)
        assertEquals("m1", vm.sets()[0].techniqueMediaId)
    }

    @Test
    fun aSetWithAVideoAsksBeforeReplacingAndKeepsOneLink() = runTest {
        val media = Media()
        val vm = live(media = media)
        advanceUntilIdle()
        vm.start()
        val first = vm.sets()[0].id
        vm.onAddVideoClick()
        vm.onVideoSourceClick(VideoSource.Gallery)
        vm.onVideoPicked(VideoPickResult.Picked(video))
        advanceUntilIdle()

        vm.onAddVideoClick()
        vm.onVideoTargetSet(first)
        vm.onVideoSourceClick(VideoSource.Gallery)
        val ask = vm.state.value.dialog as LiveDialog.ConfirmReplaceVideo
        assertEquals(1, ask.setNumber)
        // "Zostaw": back to the sheet, nothing opened.
        vm.cancelReplaceVideo()
        assertEquals(LiveDialog.AddVideo(vm.state.value.log!!.exercises.single().id, first), vm.state.value.dialog)

        vm.onVideoSourceClick(VideoSource.Gallery)
        vm.confirmReplaceVideo()
        vm.onVideoPicked(VideoPickResult.Picked(video))
        advanceUntilIdle()
        assertEquals("m2", vm.state.value.log!!.set(first)!!.techniqueMediaId)
        assertEquals(1, vm.sets().count { it.techniqueMediaId != null })
    }

    @Test
    fun aNonMp4VideoIsRefusedAndNothingIsImported() = runTest {
        val media = Media()
        val vm = live(media = media)
        advanceUntilIdle()
        vm.start()
        vm.onAddVideoClick()
        vm.onVideoSourceClick(VideoSource.Gallery)
        vm.onVideoPicked(VideoPickResult.Picked(video.copy(contentType = "video/quicktime")))
        advanceUntilIdle()
        assertEquals(LiveMessage.VideoRejected(VideoProblem.UNSUPPORTED_FORMAT), vm.state.value.message)
        assertTrue(media.assets.value.isEmpty())
    }

    @Test
    fun withoutATrainerTheButtonGivesWayToAHint() = runTest {
        val vm = live(client = object : CurrentClient by TestClient {
            override val hasNoTrainer = true
        })
        advanceUntilIdle()
        assertTrue(vm.state.value.noTrainer)
    }
}
