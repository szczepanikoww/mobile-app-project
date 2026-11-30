package pl.trainer.data

import kotlin.time.Duration.Companion.minutes
import pl.trainer.domain.LoggedExercise
import pl.trainer.domain.LoggedSet
import pl.trainer.domain.Measurement
import pl.trainer.domain.PersonalRecord
import pl.trainer.domain.PlannedExercise
import pl.trainer.domain.PlannedSet
import pl.trainer.domain.SetKind
import pl.trainer.domain.WorkoutResult

/*
 * Synthetic results of the demo trainee Katarzyna Nowak (c1): one coached workout (session s11, 22 Oct) and one she
 * did alone (25 Oct). Invented numbers only.
 */

private fun planned(id: String, name: String, sets: Int, reps: Int, kg: Int?, warmUp: Boolean = false) = PlannedExercise(
    id = id, exerciseId = "ex-$id", name = name,
    sets = buildList {
        if (warmUp) add(PlannedSet("$id-w", SetKind.Warmup, reps, reps, kg?.let { it * 500 }))
        repeat(sets) { add(PlannedSet("$id-$it", SetKind.Working, reps, reps, kg?.times(1000))) }
    },
)

private fun done(id: String, plan: String?, kg: Int?, reps: Int, done: Boolean = true, rpe: Double? = null, video: String? = null, kind: SetKind = SetKind.Working) =
    LoggedSet(id, kind, kg?.times(1000), reps, rpe, done = done, videoId = video, plannedSetId = plan)

private val pushA = listOf(
    planned("pe1", "Przysiad ze sztangą", sets = 4, reps = 5, kg = 90, warmUp = true),
    planned("pe2", "Wyciskanie hantli na ławce", sets = 3, reps = 8, kg = 24),
    planned("pe3", "Wiosłowanie hantlą", sets = 3, reps = 10, kg = 22),
    PlannedExercise("pe4", "ex-pe4", "Deska", sets = List(3) { PlannedSet("pe4-$it", SetKind.Working, durationSeconds = 45) }),
)

fun demoWorkouts(): List<WorkoutResult> = listOf(
    WorkoutResult(
        id = "w2", name = "Push A", planDayName = "Dzień 1",
        startedAt = demoAt(10, 25, 18, 5), finishedAt = demoAt(10, 25, 18, 5) + 52.minutes,
        note = "Bark trochę ciągnął przy wyciskaniu.", planned = pushA,
        exercises = listOf(
            LoggedExercise("le5", "ex-pe1", "Przysiad ze sztangą", plannedExerciseId = "pe1", sets = listOf(
                done("s5w", "pe1-w", 45, 5, kind = SetKind.Warmup),
                done("s51", "pe1-0", 90, 5, rpe = 7.5), done("s52", "pe1-1", 90, 5, rpe = 8.0),
                done("s53", "pe1-2", 92, 5, rpe = 8.5, video = "demo-video-1"), done("s54", "pe1-3", 92, 5, rpe = 9.0),
            )),
            LoggedExercise("le6", "ex-pe2", "Wyciskanie hantli na ławce", plannedExerciseId = "pe2", note = "Lżej przez bark.", sets = listOf(
                done("s61", "pe2-0", 22, 8), done("s62", "pe2-1", 22, 8), done("s63", "pe2-2", 22, 6),
            )),
            LoggedExercise("le7", "ex-pe3", "Wiosłowanie hantlą", plannedExerciseId = "pe3", sets = listOf(
                done("s71", "pe3-0", 22, 10), done("s72", "pe3-1", 22, 10), done("s73", "pe3-2", 22, 10),
            )),
        ),
    ),
    WorkoutResult(
        id = "w1", name = "Push A", planDayName = "Dzień 1", sessionId = "s11", place = "Studio Centrum",
        startedAt = demoAt(10, 22, 9, 0), finishedAt = demoAt(10, 22, 9, 0) + 58.minutes, planned = pushA,
        exercises = listOf(
            LoggedExercise("le1", "ex-pe1", "Przysiad ze sztangą", plannedExerciseId = "pe1", sets = listOf(
                done("s1w", "pe1-w", 45, 5, kind = SetKind.Warmup),
                done("s11", "pe1-0", 90, 5), done("s12", "pe1-1", 90, 5), done("s13", "pe1-2", 90, 4), done("s14", "pe1-3", 85, 5),
            )),
            LoggedExercise("le2", "ex-pe2", "Wyciskanie hantli na ławce", plannedExerciseId = "pe2", sets = listOf(
                done("s21", "pe2-0", 24, 8), done("s22", "pe2-1", 24, 8), done("s23", "pe2-2", 24, 8, done = false),
            )),
            LoggedExercise("le3", "ex-pe3", "Wiosłowanie hantlą", plannedExerciseId = "pe3", sets = listOf(
                done("s31", "pe3-0", 22, 10), done("s32", "pe3-1", 24, 10), done("s33", "pe3-2", 24, 10),
            )),
            LoggedExercise("le4", "ex-x", "Unoszenie bokiem", sets = listOf(done("s41", null, 8, 15), done("s42", null, 8, 15))),
        ),
    ),
)

fun demoRecords(): List<PersonalRecord> = listOf(
    PersonalRecord("Przysiad ze sztangą", 92_000, 5, demoAt(10, 25, 18, 30)),
    PersonalRecord("Wiosłowanie hantlą", 24_000, 10, demoAt(10, 22, 9, 40)),
    PersonalRecord("Wyciskanie hantli na ławce", 24_000, 8, demoAt(10, 22, 9, 25)),
)

fun demoMeasurements(): List<Measurement> = listOf(
    Measurement("BODY_WEIGHT", 64_200, demoAt(10, 27, 7, 30)),
    Measurement("WAIST", 71_000, demoAt(10, 27, 7, 30)),
    Measurement("BODY_WEIGHT", 64_900, demoAt(10, 13, 7, 30)),
    Measurement("WAIST", 72_500, demoAt(10, 13, 7, 30)),
    Measurement("HIPS", 96_000, demoAt(10, 13, 7, 30)),
)
