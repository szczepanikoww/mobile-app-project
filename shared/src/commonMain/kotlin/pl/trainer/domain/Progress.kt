package pl.trainer.domain

import kotlin.time.Duration
import kotlin.time.Instant

/*
 * A trainee's results as the trainer sees them (docs/plans/trainer-redesign.md, "Trainee results"): logged workouts
 * with the plan day they followed, personal records and body measurements. The trainee may log less or differently
 * than planned; nothing here enforces the plan, it only compares.
 */

/** The contract's set types (WARM_UP, WORKING, DROP). */
enum class SetKind { Warmup, Working, Drop;
    companion object {
        fun of(name: String) = when (name.uppercase()) {
            "WARM_UP", "WARMUP" -> Warmup
            "DROP" -> Drop
            else -> Working
        }
    }
}

data class PlannedSet(
    val id: String,
    val kind: SetKind,
    val repsMin: Int? = null,
    val repsMax: Int? = null,
    val weightGrams: Int? = null,
    val durationSeconds: Int? = null,
    val distanceMeters: Int? = null,
    val rpe: Double? = null,
)

data class PlannedExercise(
    val id: String,
    val exerciseId: String,
    val name: String,
    val sets: List<PlannedSet>,
    val note: String? = null,
)

data class LoggedSet(
    val id: String,
    val kind: SetKind,
    val weightGrams: Int? = null,
    val reps: Int? = null,
    val rpe: Double? = null,
    val durationSeconds: Int? = null,
    val distanceMeters: Int? = null,
    /** Ticked by the trainee; an unticked set was not done. */
    val done: Boolean = true,
    /** A technique video recorded for this set. */
    val videoId: String? = null,
    val plannedSetId: String? = null,
)

data class LoggedExercise(
    val id: String,
    val exerciseId: String,
    val name: String,
    val sets: List<LoggedSet>,
    val plannedExerciseId: String? = null,
    val note: String? = null,
)

data class WorkoutResult(
    val id: String,
    val name: String,
    val startedAt: Instant,
    val finishedAt: Instant? = null,
    val inProgress: Boolean = false,
    /** The coached session this workout belongs to; null for a workout the trainee did alone. */
    val sessionId: String? = null,
    val note: String? = null,
    val place: String? = null,
    val planDayName: String? = null,
    val planned: List<PlannedExercise> = emptyList(),
    val exercises: List<LoggedExercise> = emptyList(),
) {
    val duration: Duration? get() = finishedAt?.let { it - startedAt }
    val videoCount: Int get() = exercises.sumOf { e -> e.sets.count { it.videoId != null } }
}

data class PersonalRecord(val exerciseName: String, val weightGrams: Int, val reps: Int, val at: Instant)

/** [kind] as the server stores it (e.g. BODY_WEIGHT, WAIST); values in thousandths of the unit. */
data class Measurement(val kind: String, val valueThousandths: Long, val at: Instant)

/** A technique video the trainee sent in chat and the trainer has not answered yet. */
data class PendingVideo(val mediaId: String, val clientId: String, val caption: String, val sentAt: Instant)

/** One part of the trainee's results: loaded, or refused because the trainee did not share it, or failed. */
sealed interface ProgressPart<out T> {
    data object Loading : ProgressPart<Nothing>
    data class Ready<T>(val items: List<T>) : ProgressPart<T>
    data object NotShared : ProgressPart<Nothing>
    data object Failed : ProgressPart<Nothing>
}

data class ClientProgress(
    val clientId: String,
    val workouts: ProgressPart<WorkoutResult> = ProgressPart.Loading,
    val records: ProgressPart<PersonalRecord> = ProgressPart.Loading,
    val measurements: ProgressPart<Measurement> = ProgressPart.Loading,
)

// ---------------------------------------------------------------- plan versus result

/** How one set went against its plan. */
enum class SetOutcome { AsPlanned, Below, Above, Skipped, Extra }

/** A planned set and the set logged against it; either side may be missing. */
data class SetComparison(val planned: PlannedSet?, val logged: LoggedSet?, val outcome: SetOutcome)

enum class ExerciseOutcome { FromPlan, Skipped, Added }

/** One exercise of the workout: its plan (if any), what was logged (if anything) and the sets side by side. */
data class ExerciseComparison(
    val name: String,
    val planned: PlannedExercise?,
    val logged: LoggedExercise?,
    val outcome: ExerciseOutcome,
    val sets: List<SetComparison>,
)

data class WorkoutComparison(
    val exercises: List<ExerciseComparison>,
    /** Planned sets the trainee did (any result), and all planned sets. */
    val plannedSetsDone: Int,
    val plannedSets: Int,
    /** Done sets in total, including sets the trainee added. */
    val setsDone: Int,
)

/**
 * Pairs the logged workout with its plan day. Exercises follow the logged order, then planned exercises the trainee
 * did not start (skipped). Sets are paired by their planned-set link; unlinked logged sets are extras.
 */
fun WorkoutResult.compare(): WorkoutComparison {
    val plannedById = planned.associateBy { it.id }
    val usedPlans = mutableSetOf<String>()
    val rows = mutableListOf<ExerciseComparison>()
    for (logged in exercises) {
        val plan = logged.plannedExerciseId?.let(plannedById::get)
        if (plan != null) usedPlans += plan.id
        rows += ExerciseComparison(
            name = logged.name,
            planned = plan,
            logged = logged,
            outcome = if (plan != null) ExerciseOutcome.FromPlan else ExerciseOutcome.Added,
            sets = pairSets(plan?.sets.orEmpty(), logged.sets),
        )
    }
    for (plan in planned) {
        if (plan.id in usedPlans) continue
        rows += ExerciseComparison(plan.name, plan, null, ExerciseOutcome.Skipped, plan.sets.map { SetComparison(it, null, SetOutcome.Skipped) })
    }
    val all = rows.flatMap { it.sets }
    return WorkoutComparison(
        exercises = rows,
        plannedSetsDone = all.count { it.planned != null && it.logged?.done == true },
        plannedSets = all.count { it.planned != null },
        setsDone = all.count { it.logged?.done == true },
    )
}

private fun pairSets(planned: List<PlannedSet>, logged: List<LoggedSet>): List<SetComparison> {
    val loggedByPlan = logged.filter { it.plannedSetId != null }.associateBy { it.plannedSetId }
    val result = mutableListOf<SetComparison>()
    // Keep the logged order; a planned set nobody logged against goes where the plan had it.
    val pending = planned.toMutableList()
    for (set in logged) {
        val plan = set.plannedSetId?.let { id -> pending.firstOrNull { it.id == id } }
        if (plan != null) {
            // Planned sets before this one that have no logged set were skipped.
            while (pending.first() != plan) {
                val skipped = pending.removeAt(0)
                if (skipped.id !in loggedByPlan) result += SetComparison(skipped, null, SetOutcome.Skipped)
            }
            pending.removeAt(0)
            result += SetComparison(plan, set, outcomeOf(plan, set))
        } else {
            result += SetComparison(null, set, if (set.done) SetOutcome.Extra else SetOutcome.Skipped)
        }
    }
    pending.filter { it.id !in loggedByPlan }.forEach { result += SetComparison(it, null, SetOutcome.Skipped) }
    return result
}

/** Below when the trainee did fewer reps than the plan's minimum or less weight/time/distance; Above when more. */
fun outcomeOf(plan: PlannedSet, set: LoggedSet): SetOutcome {
    if (!set.done) return SetOutcome.Skipped
    val comparisons = listOfNotNull(
        plan.repsMin?.let { min -> set.reps?.let { reps -> if (reps < min) -1 else if (plan.repsMax != null && reps > plan.repsMax) 1 else 0 } },
        plan.weightGrams?.let { w -> set.weightGrams?.compareTo(w)?.coerceIn(-1, 1) },
        plan.durationSeconds?.let { d -> set.durationSeconds?.compareTo(d)?.coerceIn(-1, 1) },
        plan.distanceMeters?.let { d -> set.distanceMeters?.compareTo(d)?.coerceIn(-1, 1) },
    )
    return when {
        comparisons.any { it < 0 } -> SetOutcome.Below
        comparisons.any { it > 0 } -> SetOutcome.Above
        else -> SetOutcome.AsPlanned
    }
}
