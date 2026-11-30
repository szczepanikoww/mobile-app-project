package pl.trainer

import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*
import kotlin.time.Instant
import pl.trainer.data.DemoTrainerRepository
import pl.trainer.domain.*
import pl.trainer.presentation.*

/** Trainee results for the trainer (docs/plans/trainer-redesign.md, "Trainee results"). */
@OptIn(ExperimentalCoroutinesApi::class)
class TraineeResultsTest {
    private val stores = mutableListOf<ViewModelStore>()

    @BeforeTest fun before() { Dispatchers.setMain(StandardTestDispatcher()) }
    @AfterTest fun after() { stores.forEach { it.clear() }; Dispatchers.resetMain() }
    private fun model(repository: TrainerRepository) = TrainerViewModel(repository).also { model ->
        stores += ViewModelStore().also { it.put("test", model) }
    }

    private val start = Instant.parse("2026-10-22T08:00:00Z")
    private fun plannedSet(id: String, reps: Int, kg: Int?, kind: SetKind = SetKind.Working) = PlannedSet(id, kind, reps, reps, kg?.times(1000))
    private fun set(id: String, plan: String?, kg: Int?, reps: Int, done: Boolean = true) = LoggedSet(id, SetKind.Working, kg?.times(1000), reps, done = done, plannedSetId = plan)

    @Test fun eachSetIsComparedWithItsPlan() {
        val squat = PlannedExercise("pe1", "ex1", "Przysiad", listOf(plannedSet("a", 5, 90), plannedSet("b", 5, 90), plannedSet("c", 5, 90), plannedSet("d", 5, 90)))
        val workout = WorkoutResult("w", "Push", start, planned = listOf(squat), exercises = listOf(
            LoggedExercise("l1", "ex1", "Przysiad", plannedExerciseId = "pe1", sets = listOf(
                set("1", "a", 90, 5), set("2", "b", 92, 5), set("3", "c", 90, 4), set("4", "d", 90, 5, done = false),
            )),
        ))
        val row = workout.compare().exercises.single()
        assertEquals(ExerciseOutcome.FromPlan, row.outcome)
        assertEquals(listOf(SetOutcome.AsPlanned, SetOutcome.Above, SetOutcome.Below, SetOutcome.Skipped), row.sets.map { it.outcome })
        val summary = workout.compare()
        assertEquals(3, summary.plannedSetsDone)
        assertEquals(4, summary.plannedSets)
    }

    @Test fun missingPlannedSetsAndExercisesAreSkippedAndUnplannedOnesAreMarked() {
        val press = PlannedExercise("pe1", "ex1", "Wyciskanie", listOf(plannedSet("a", 8, 24), plannedSet("b", 8, 24), plannedSet("c", 8, 24)))
        val plank = PlannedExercise("pe2", "ex2", "Deska", listOf(plannedSet("p", 1, null)))
        val workout = WorkoutResult("w", "Push", start, planned = listOf(press, plank), exercises = listOf(
            // The trainee logged the first and the third planned set and one of their own.
            LoggedExercise("l1", "ex1", "Wyciskanie", plannedExerciseId = "pe1", sets = listOf(set("1", "a", 24, 8), set("2", "c", 24, 8), set("3", null, 20, 10))),
            LoggedExercise("l2", "ex9", "Unoszenie bokiem", sets = listOf(set("4", null, 8, 15))),
        ))
        val rows = workout.compare().exercises
        assertEquals(listOf("Wyciskanie", "Unoszenie bokiem", "Deska"), rows.map { it.name })
        assertEquals(listOf(SetOutcome.AsPlanned, SetOutcome.Skipped, SetOutcome.AsPlanned, SetOutcome.Extra), rows[0].sets.map { it.outcome })
        assertEquals("b", rows[0].sets[1].planned?.id)
        assertEquals(ExerciseOutcome.Added, rows[1].outcome)
        assertEquals(ExerciseOutcome.Skipped, rows[2].outcome)
        assertEquals(listOf(SetOutcome.Skipped), rows[2].sets.map { it.outcome })
    }

    @Test fun theClientCardLoadsWorkoutsRecordsAndMeasurements() = runTest {
        val model = model(DemoTrainerRepository(0))
        advanceUntilIdle()
        model.navigate(Route.ClientDetail("c1"))
        advanceUntilIdle()
        val progress = assertNotNull(model.state.value.progress)
        assertEquals("c1", progress.clientId)
        val workouts = assertIs<ProgressPart.Ready<WorkoutResult>>(progress.workouts).items
        // One coached workout (session s11) and one done alone.
        assertEquals(setOf("s11", null), workouts.map { it.sessionId }.toSet())
        assertTrue(assertIs<ProgressPart.Ready<PersonalRecord>>(progress.records).items.isNotEmpty())
        assertTrue(assertIs<ProgressPart.Ready<Measurement>>(progress.measurements).items.isNotEmpty())
    }

    @Test fun resultsTheTraineeDidNotShareShowAsNotShared() = runTest {
        val repo = object : TrainerRepository by DemoTrainerRepository(0) {
            override suspend fun clientWorkouts(clientId: String): List<WorkoutResult> = demoWorkoutsOrDenied()
            override suspend fun clientRecords(clientId: String): List<PersonalRecord> = emptyList()
            override suspend fun clientMeasurements(clientId: String): List<Measurement> = throw TrainerException(Failure.Denied)
            private fun demoWorkoutsOrDenied(): Nothing = throw TrainerException(Failure.Denied)
        }
        val model = model(repo)
        advanceUntilIdle()
        model.navigate(Route.ClientDetail("c1"))
        advanceUntilIdle()
        val progress = assertNotNull(model.state.value.progress)
        assertEquals(ProgressPart.NotShared, progress.workouts)
        assertEquals(ProgressPart.Ready(emptyList<PersonalRecord>()), progress.records)
        assertEquals(ProgressPart.NotShared, progress.measurements)
    }

    @Test fun videosWaitingForAReplyCountInNeedsAttention() = runTest {
        val video = PendingVideo("m1", "c1", "Przysiad · seria 2/4", start)
        val base = DemoTrainerRepository(0)
        val repo = object : TrainerRepository by base {
            override suspend fun load(): TrainerDashboard = base.load().copy(pendingVideos = listOf(video))
        }
        val model = model(repo)
        advanceUntilIdle()
        val state = model.state.value
        assertEquals(listOf(video), state.pendingVideos)
        assertEquals(state.openRequests.size + 1, state.attentionCount)
    }
}
