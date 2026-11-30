package com.trainingapp.server

import com.trainingapp.contract.api.ApiError
import com.trainingapp.contract.api.AssignPlanRequest
import com.trainingapp.contract.api.AssignedPlanDto
import com.trainingapp.contract.api.WorkoutLogDto
import com.trainingapp.contract.exercise.Equipment
import com.trainingapp.contract.exercise.ExerciseDto
import com.trainingapp.contract.exercise.MuscleGroup
import com.trainingapp.contract.exercise.TrackingType
import com.trainingapp.contract.exercise.UpsertExerciseRequest
import com.trainingapp.contract.plan.PlanBodyDto
import com.trainingapp.contract.plan.PlanDayDto
import com.trainingapp.contract.plan.PlanVersionDto
import com.trainingapp.contract.plan.PlannedExerciseDto
import com.trainingapp.contract.plan.PlannedSetDto
import com.trainingapp.contract.plan.PublishPlanRequest
import com.trainingapp.contract.plan.PublishPlanResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrainingTest {

    private val base = "/api/v1/trainer"

    private fun uuid() = UUID.randomUUID().toString()

    private suspend fun HttpClient.createExercise(id: String = uuid(), name: String = "Rozpiętki na wyciągu"): ExerciseDto {
        val response = put("$base/exercises/$id") {
            setBody(UpsertExerciseRequest(id, mapOf("pl" to name), MuscleGroup.CHEST, equipment = Equipment.CABLE, trackingType = TrackingType.WEIGHT_REPS))
        }
        assertEquals(HttpStatusCode.OK, response.status)
        return response.body()
    }

    private fun body(exerciseId: String, name: String = "Push A") = PlanBodyDto(
        name = name,
        days = listOf(
            PlanDayDto(
                id = "day-1",
                name = "Dzień 1",
                exercises = listOf(
                    PlannedExerciseDto(
                        id = "pe-1",
                        exerciseId = exerciseId,
                        restSeconds = 90,
                        sets = listOf(PlannedSetDto(id = "set-1", repsMin = 8, repsMax = 8, weightGrams = 40000)),
                    ),
                ),
            ),
        ),
    )

    private suspend fun HttpClient.publishNew(exerciseId: String, operationId: String = uuid()) =
        post("$base/plans") { setBody(PublishPlanRequest(operationId, body = body(exerciseId))) }

    // ---------------------------------------------------------------- exercises

    @Test
    fun `a custom exercise can be created, listed and is private to its trainer`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val created = trainer.createExercise()
        assertEquals(Seed.TRAINER.toString(), created.ownerTrainerId)
        assertEquals("trainer", created.source)

        val listed = trainer.get("$base/exercises").body<List<ExerciseDto>>()
        assertEquals("Rozpiętki na wyciągu", listed.single { it.id == created.id }.names["pl"])

        val other = signedIn("demo-other-trainer").get("$base/exercises").body<List<ExerciseDto>>()
        assertTrue(other.none { it.id == created.id })

        // A path id that differs from the body id is rejected, as is editing someone else's exercise.
        val mismatch = trainer.put("$base/exercises/${uuid()}") {
            setBody(UpsertExerciseRequest(uuid(), mapOf("pl" to "Martwy ciąg"), MuscleGroup.LOWER_BACK, equipment = Equipment.BARBELL, trackingType = TrackingType.WEIGHT_REPS))
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, mismatch.status)
        val foreign = signedIn("demo-other-trainer").put("$base/exercises/${created.id}") {
            setBody(UpsertExerciseRequest(created.id, mapOf("pl" to "Zmienione"), MuscleGroup.CHEST, equipment = Equipment.CABLE, trackingType = TrackingType.WEIGHT_REPS))
        }
        assertEquals(HttpStatusCode.Forbidden, foreign.status)
    }

    // ---------------------------------------------------------------- plans

    @Test
    fun `publishing a plan is idempotent by operation id`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val exercise = trainer.createExercise()
        val operationId = uuid()
        val first = trainer.publishNew(exercise.id, operationId)
        assertTrue(first.status == HttpStatusCode.OK || first.status == HttpStatusCode.Created, "status: ${first.status}")
        val firstBody = first.body<PublishPlanResponse>()
        assertEquals(1, firstBody.version.number)
        assertEquals(1, firstBody.template.latestVersion)

        val second = trainer.publishNew(exercise.id, operationId).body<PublishPlanResponse>()
        assertEquals(firstBody.version.id, second.version.id)
        assertEquals(firstBody.template.id, second.template.id)
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.plan_version WHERE operation_id = '$operationId'"))
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.plan_template WHERE owner_trainer_id = '${Seed.TRAINER}'"))
        assertEquals("pe-1", firstBody.version.body.days.single().exercises.single().id)
    }

    @Test
    fun `a new version needs the current base version`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val exercise = trainer.createExercise()
        val v1 = trainer.publishNew(exercise.id).body<PublishPlanResponse>()
        val templateId = v1.template.id

        val v2 = trainer.post("$base/plans/$templateId/versions") {
            setBody(PublishPlanRequest(uuid(), templateId, baseVersion = 1, body = body(exercise.id, "Push A v2")))
        }
        assertEquals(HttpStatusCode.OK, v2.status)
        val v2Body = v2.body<PublishPlanResponse>()
        assertEquals(2, v2Body.version.number)
        assertEquals(1, v2Body.version.basedOnVersion)
        assertEquals(2, v2Body.template.latestVersion)

        val stale = trainer.post("$base/plans/$templateId/versions") {
            setBody(PublishPlanRequest(uuid(), templateId, baseVersion = 1, body = body(exercise.id, "Push A v3")))
        }
        assertEquals(HttpStatusCode.Conflict, stale.status)
        assertEquals("CONFLICT", stale.body<ApiError>().code)
        assertEquals(2L, TrainerTestDatabase.count("SELECT count(*) FROM training.plan_version WHERE template_id = '$templateId'"))

        // Version 1 is immutable history: its content is unchanged.
        val old = trainer.get("$base/plans/$templateId/versions/1").body<PlanVersionDto>()
        assertEquals("Push A", old.body.name)
        assertEquals(HttpStatusCode.NotFound, signedIn("demo-other-trainer").get("$base/plans/$templateId/versions/1").status)
    }

    @Test
    fun `a plan cannot use another trainer's exercise`() = apiTest {
        val foreign = signedIn("demo-other-trainer").createExercise()
        val trainer = signedIn("demo-trainer")
        val response = trainer.publishNew(foreign.id)
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("INVALID_INPUT", response.body<ApiError>().code)
        assertEquals(0L, TrainerTestDatabase.count("SELECT count(*) FROM training.plan_template WHERE owner_trainer_id = '${Seed.TRAINER}'"))
    }

    // ---------------------------------------------------------------- assignment

    @Test
    fun `assigning a plan replaces the previous active assignment`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val exercise = trainer.createExercise()
        val v1 = trainer.publishNew(exercise.id).body<PublishPlanResponse>()
        val templateId = v1.template.id
        val v2 = trainer.post("$base/plans/$templateId/versions") {
            setBody(PublishPlanRequest(uuid(), templateId, baseVersion = 1, body = body(exercise.id, "Push A v2")))
        }.body<PublishPlanResponse>()

        val operationId = uuid()
        val first = trainer.post("$base/clients/${Seed.REL_1}/assigned-plan") { setBody(AssignPlanRequest(v1.version.id, operationId = operationId)) }
        assertEquals(HttpStatusCode.Created, first.status)
        val firstDto = first.body<AssignedPlanDto>()
        assertEquals("ACTIVE", firstDto.status)
        assertEquals(1, firstDto.versionNumber)

        // A retry of the same operation returns the same assignment.
        val retry = trainer.post("$base/clients/${Seed.REL_1}/assigned-plan") { setBody(AssignPlanRequest(v1.version.id, operationId = operationId)) }.body<AssignedPlanDto>()
        assertEquals(firstDto.id, retry.id)
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.assigned_plan WHERE relationship_id = '${Seed.REL_1}'"))

        val second = trainer.post("$base/clients/${Seed.REL_1}/assigned-plan") { setBody(AssignPlanRequest(v2.version.id, operationId = uuid())) }
        assertEquals(HttpStatusCode.Created, second.status)
        assertEquals(2, second.body<AssignedPlanDto>().versionNumber)
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.assigned_plan WHERE relationship_id = '${Seed.REL_1}' AND status = 'REPLACED' AND id = '${firstDto.id}'"))
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.assigned_plan WHERE relationship_id = '${Seed.REL_1}' AND status = 'ACTIVE'"))
        assertEquals(2, trainer.get("$base/clients/${Seed.REL_1}/assigned-plan").body<AssignedPlanDto>().versionNumber)

        // Another trainer cannot assign to this client.
        val foreign = signedIn("demo-other-trainer").post("$base/clients/${Seed.REL_1}/assigned-plan") { setBody(AssignPlanRequest(v1.version.id, operationId = uuid())) }
        assertEquals(HttpStatusCode.NotFound, foreign.status)
    }

    @Test
    fun `a plan for one session keeps the current plan`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val exercise = trainer.createExercise()
        val default = trainer.publishNew(exercise.id).body<PublishPlanResponse>()
        val other = trainer.publishNew(exercise.id).body<PublishPlanResponse>()
        trainer.post("$base/clients/${Seed.REL_1}/assigned-plan") { setBody(AssignPlanRequest(default.version.id, operationId = uuid())) }

        val forSession = trainer.post("$base/clients/${Seed.REL_1}/assigned-plan") {
            setBody(AssignPlanRequest(other.version.id, sessionId = Seed.CONFIRMED_SESSION, operationId = uuid()))
        }
        assertEquals(HttpStatusCode.Created, forSession.status)
        assertEquals("SESSION", forSession.body<AssignedPlanDto>().status)
        // The default plan is still the current one.
        assertEquals(default.version.id, trainer.get("$base/clients/${Seed.REL_1}/assigned-plan").body<AssignedPlanDto>().planVersionId)

        // A second plan for the same session replaces only the first one.
        trainer.post("$base/clients/${Seed.REL_1}/assigned-plan") {
            setBody(AssignPlanRequest(default.version.id, sessionId = Seed.CONFIRMED_SESSION, operationId = uuid()))
        }
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.assigned_plan WHERE session_id = '${Seed.CONFIRMED_SESSION}' AND status = 'SESSION'"))
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM training.assigned_plan WHERE relationship_id = '${Seed.REL_1}' AND status = 'ACTIVE'"))
    }

    @Test
    fun `a trainer note on an exercise is private to the trainer and removable`() = apiTest {
        val trainer = signedIn("demo-trainer")
        // The test seed has no global library; the same rules apply to an own exercise.
        val exerciseId = trainer.createExercise().id
        val path = "$base/exercises/$exerciseId/note"
        assertEquals("", trainer.get(path).body<com.trainingapp.contract.exercise.TrainerExerciseNoteDto>().note)

        val saved = trainer.put(path) { setBody(com.trainingapp.contract.exercise.TrainerExerciseNoteDto(exerciseId, "  Łokcie blisko tułowia  ")) }
        assertEquals(HttpStatusCode.OK, saved.status)
        assertEquals("Łokcie blisko tułowia", trainer.get(path).body<com.trainingapp.contract.exercise.TrainerExerciseNoteDto>().note)
        // Another trainer cannot see this trainer's own exercise, so not its note either.
        assertEquals(HttpStatusCode.NotFound, signedIn("demo-other-trainer").get(path).status)

        trainer.put(path) { setBody(com.trainingapp.contract.exercise.TrainerExerciseNoteDto(exerciseId, " ")) }
        assertEquals(0L, TrainerTestDatabase.count("SELECT count(*) FROM training.exercise_trainer_note"))
        assertEquals(HttpStatusCode.NotFound, trainer.get("$base/exercises/${uuid()}/note").status)
    }

    // ---------------------------------------------------------------- client progress

    @Test
    fun `workout history needs the workout history grant`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val exercise = trainer.createExercise()
        val workoutId = uuid()
        val workoutExerciseId = uuid()
        val setId = uuid()
        TrainerTestDatabase.exec(
            """
            INSERT INTO training.workout_log (id, client_id, name, state, started_at, finished_at, time_zone)
            VALUES ('$workoutId', '${Seed.CLIENT_1}', 'Klatka', 'FINISHED', now() - interval '2 hours', now() - interval '1 hour', 'Europe/Warsaw');
            INSERT INTO training.workout_exercise (id, workout_log_id, position, exercise_id)
            VALUES ('$workoutExerciseId', '$workoutId', 0, '${exercise.id}');
            INSERT INTO training.set_log (id, workout_exercise_id, workout_log_id, exercise_id, position, type, weight_grams, reps, completed_at)
            VALUES ('$setId', '$workoutExerciseId', '$workoutId', '${exercise.id}', 0, 'WORKING', 80000, 6, now() - interval '90 minutes');
            """.trimIndent(),
        )

        val response = trainer.get("$base/clients/${Seed.REL_1}/workouts")
        assertEquals(HttpStatusCode.OK, response.status)
        val log = response.body<List<WorkoutLogDto>>().single()
        assertEquals("Klatka", log.name)
        val set = log.exercises.single().sets.single()
        assertEquals(80000, set.weightGrams)
        assertEquals(6, set.reps)
        assertEquals("Rozpiętki na wyciągu", log.exercises.single().exerciseName)

        // REL_3 shared nothing: the read is refused and the refusal is audited.
        val denied = trainer.get("$base/clients/${Seed.REL_3}/workouts")
        assertEquals(HttpStatusCode.Forbidden, denied.status)
        assertEquals(1L, TrainerTestDatabase.count("SELECT count(*) FROM platform.audit_record WHERE relationship_id = '${Seed.REL_3}' AND outcome = 'DENIED'"))

        assertEquals(HttpStatusCode.NotFound, signedIn("demo-other-trainer").get("$base/clients/${Seed.REL_1}/workouts").status)
    }

    @Test
    fun `a workout read carries the plan day it followed, so plan and result can be compared`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val planned = trainer.createExercise()
        val extra = trainer.createExercise(name = "Wiosłowanie hantlą")
        val version = trainer.publishNew(planned.id).body<PublishPlanResponse>().version
        val workoutId = uuid()
        val fromPlan = uuid()
        val added = uuid()
        TrainerTestDatabase.exec(
            """
            INSERT INTO training.workout_log (id, client_id, plan_version_id, plan_day_id, name, state, started_at, finished_at, time_zone, note)
            VALUES ('$workoutId', '${Seed.CLIENT_1}', '${version.id}', 'day-1', 'Push A', 'FINISHED', now() - interval '2 hours', now() - interval '1 hour', 'Europe/Warsaw', 'Ciężko dziś');
            INSERT INTO training.workout_exercise (id, workout_log_id, position, exercise_id, planned_exercise_id)
            VALUES ('$fromPlan', '$workoutId', 0, '${planned.id}', 'pe-1'), ('$added', '$workoutId', 1, '${extra.id}', NULL);
            INSERT INTO training.set_log (id, workout_exercise_id, workout_log_id, exercise_id, position, type, planned_set_id, weight_grams, reps, completed_at)
            VALUES ('${uuid()}', '$fromPlan', '$workoutId', '${planned.id}', 0, 'WORKING', 'set-1', 40000, 6, now() - interval '90 minutes'),
                   ('${uuid()}', '$added', '$workoutId', '${extra.id}', 0, 'WORKING', NULL, 20000, 10, now() - interval '80 minutes');
            """.trimIndent(),
        )

        val log = trainer.get("$base/clients/${Seed.REL_1}/workouts").body<List<WorkoutLogDto>>().single { it.id == workoutId }
        assertEquals("Dzień 1", log.planDayName)
        assertEquals("Ciężko dziś", log.note)
        val target = log.planned.single()
        assertEquals("pe-1", target.id)
        assertEquals(planned.id, target.exerciseId)
        assertEquals(8, target.sets.single().repsMin)
        assertEquals(40000, target.sets.single().weightGrams)
        val done = log.exercises.single { it.id == fromPlan }
        assertEquals("pe-1", done.plannedExerciseId)
        assertEquals("set-1", done.sets.single().plannedSetId)
        // An exercise the client added has no plan counterpart.
        assertEquals(null, log.exercises.single { it.id == added }.plannedExerciseId)
    }

    @Test
    fun `technique videos wait on the dashboard until the trainer replies to them`() = apiTest {
        val trainer = signedIn("demo-trainer")
        val conversation = uuid()
        val media = uuid()
        TrainerTestDatabase.exec(
            """
            INSERT INTO messaging.conversation (id, relationship_id, last_seq) VALUES ('$conversation', '${Seed.REL_1}', 1)
            ON CONFLICT (relationship_id) DO NOTHING;
            INSERT INTO media.media_asset (id, owner_user_id, relationship_id, kind, state, content_type, size_bytes, storage_key, ready_at)
            VALUES ('$media', '${Seed.CLIENT_1}', '${Seed.REL_1}', 'TECHNIQUE_VIDEO', 'READY', 'video/mp4', 10, 'k/$media', now());
            """.trimIndent(),
        )
        val conv = TrainerTestDatabase.query("SELECT id FROM messaging.conversation WHERE relationship_id = '${Seed.REL_1}'") { rs -> rs.next(); rs.getString(1) }
        val clientMessage = uuid()
        TrainerTestDatabase.exec(
            """
            INSERT INTO messaging.message (id, conversation_id, seq, sender_id, body, created_at)
            VALUES ('$clientMessage', '$conv', 1001, '${Seed.CLIENT_1}', 'Przysiad · seria 2/4', now());
            INSERT INTO messaging.message_attachment (message_id, position, media_id) VALUES ('$clientMessage', 0, '$media');
            """.trimIndent(),
        )

        val waiting = trainer.get("$base/dashboard").body<com.trainingapp.contract.api.TrainerDashboardDto>().pendingVideos
        val video = waiting.single { it.mediaId == media }
        assertEquals(Seed.REL_1.toString(), video.clientId)
        assertEquals("Przysiad · seria 2/4", video.caption)

        // The trainer's reply quotes the video (same media): it no longer waits.
        val reply = uuid()
        TrainerTestDatabase.exec(
            """
            INSERT INTO messaging.message (id, conversation_id, seq, sender_id, body, created_at)
            VALUES ('$reply', '$conv', 1002, '${Seed.TRAINER}', 'Kolana na zewnątrz', now());
            INSERT INTO messaging.message_attachment (message_id, position, media_id) VALUES ('$reply', 0, '$media');
            """.trimIndent(),
        )
        val after = trainer.get("$base/dashboard").body<com.trainingapp.contract.api.TrainerDashboardDto>().pendingVideos
        assertTrue(after.none { it.mediaId == media })
    }
}
