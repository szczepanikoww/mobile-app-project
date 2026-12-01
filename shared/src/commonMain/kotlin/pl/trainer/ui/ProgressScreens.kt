package pl.trainer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.datetime.toLocalDateTime
import kotlin.math.roundToInt
import kotlin.time.Instant
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import pl.trainerapp.feature.chat.VideoOpenContext
import pl.trainerapp.feature.chat.rememberVideoThumbnail
import pl.trainer.domain.*
import pl.trainer.presentation.*
import pl.trainer.resources.*

/*
 * A trainee's results for the trainer (docs/plans/trainer-redesign.md, "Trainee results"): one history of coached
 * sessions and workouts done alone in the client card, records and measurements, and each workout with the plan and
 * the result side by side.
 */

// ---------------------------------------------------------------- client card sections

/**
 * The client card's history, newest first: logged workouts ("Sesja" or "Samodzielnie") and past sessions without a
 * logged workout (attendance only). When workouts are not shared, the past sessions still show.
 */
@Composable
fun ClientHistorySection(
    state: TrainerUiState,
    client: Client,
    pastSessions: List<Session>,
    onSession: (String) -> Unit,
    onWorkout: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val part = state.progress?.takeIf { it.clientId == client.id }?.workouts ?: ProgressPart.Loading
    val workouts = (part as? ProgressPart.Ready)?.items.orEmpty().filter { !it.inProgress || it.exercises.isNotEmpty() }
    val logged = workouts.mapNotNull { it.sessionId }.toSet()
    val sessions = pastSessions.filter { it.id !in logged }
    val entries: List<Pair<Instant, Any>> = (workouts.map { it.startedAt to it } + sessions.map { it.start to it }).sortedByDescending { it.first }
    Column(verticalArrangement = Arrangement.spacedBy(Layout.small)) {
        SectionTitle(tr(Res.string.progress_history))
        when (part) {
            ProgressPart.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            ProgressPart.NotShared -> SectionNote(tr(Res.string.progress_workouts_not_shared))
            ProgressPart.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                SectionNote(tr(Res.string.progress_failed), Modifier.weight(1f))
                TextButton(onClick = onRetry) { Text(tr(Res.string.retry)) }
            }
            is ProgressPart.Ready -> Unit
        }
        if (entries.isEmpty() && part !is ProgressPart.Loading) SectionNote(tr(Res.string.progress_no_history))
        entries.forEach { (_, entry) ->
            when (entry) {
                is WorkoutResult -> WorkoutRow(entry, state.data?.sessions?.find { it.id == entry.sessionId }) { onWorkout(entry.id) }
                is Session -> SessionRow(entry, client, onClick = { onSession(entry.id) }, showDate = true, finished = true)
            }
        }
    }
}

/** One logged workout in the history: date, plan day, coached or alone, sets done of planned, videos. */
@Composable
private fun WorkoutRow(workout: WorkoutResult, session: Session?, onClick: () -> Unit) {
    val language = DateFormats.defaultLanguage()
    val comparison = workout.compare()
    val date = DateFormats.date(workout.startedAt.toLocalDateTime(TrainerZone).date, language, "EEE d MMM").replaceFirstChar { it.titlecase() }
    val title = workout.title()
    val summary = listOfNotNull(
        if (comparison.plannedSets > 0) tr(Res.string.progress_sets_of, comparison.plannedSetsDone, comparison.plannedSets)
        else tr(Res.string.progress_sets, comparison.setsDone),
        workout.duration?.let { tr(Res.string.progress_minutes, it.inWholeMinutes.toInt()) },
        if (workout.inProgress) tr(Res.string.progress_in_progress) else null,
    ).joinToString(" · ")
    WhiteCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.medium)) {
            IconTile(Icons.Outlined.FitnessCenter, if (workout.sessionId != null) TileTone.Brand else TileTone.Change)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Layout.tiny)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(date, session?.location?.takeIf { it.isNotBlank() } ?: workout.place).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(Layout.small), verticalAlignment = Alignment.CenterVertically) {
                    KindChip(workout.sessionId != null)
                    if (workout.videoCount > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.tiny)) {
                        Icon(Icons.Outlined.Videocam, null, Modifier.size(16.dp), tint = AppColors.brandStrong)
                        Text(tr(Res.string.progress_videos, workout.videoCount), style = MaterialTheme.typography.labelMedium, color = AppColors.brandStrong)
                    }
                }
            }
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun KindChip(coached: Boolean) {
    val (container, content) = if (coached) AppColors.softAccent to AppColors.onSoftAccent else AppColors.changeSurface to AppColors.changeText
    Row(Modifier.background(container, Layout.pill).padding(horizontal = Layout.small, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.tiny)) {
        Icon(if (coached) Icons.Outlined.Groups else Icons.Outlined.Person, null, Modifier.size(14.dp), tint = content)
        Text(tr(if (coached) Res.string.progress_kind_session else Res.string.progress_kind_solo), style = MaterialTheme.typography.labelMedium, color = content)
    }
}

/** "Rekordy": the trainee's best result per exercise. */
@Composable
fun RecordsSection(state: TrainerUiState, clientId: String) {
    val part = state.progress?.takeIf { it.clientId == clientId }?.records ?: ProgressPart.Loading
    val language = DateFormats.defaultLanguage()
    Column(verticalArrangement = Arrangement.spacedBy(Layout.small)) {
        SectionTitle(tr(Res.string.records_title))
        when (part) {
            ProgressPart.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            ProgressPart.NotShared -> SectionNote(tr(Res.string.progress_not_shared))
            ProgressPart.Failed -> SectionNote(tr(Res.string.progress_failed))
            is ProgressPart.Ready -> if (part.items.isEmpty()) SectionNote(tr(Res.string.records_empty)) else WhiteCard {
                part.items.take(6).forEachIndexed { index, record ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = Layout.small), color = MaterialTheme.colorScheme.outlineVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.medium)) {
                        Icon(Icons.Outlined.EmojiEvents, null, Modifier.size(20.dp), tint = AppColors.warningText)
                        Column(Modifier.weight(1f)) {
                            Text(record.exerciseName, style = MaterialTheme.typography.bodyLarge)
                            Text(DateFormats.date(record.at.toLocalDateTime(TrainerZone).date, language, "d MMM yyyy"),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${kg(record.weightGrams, language)} kg × ${record.reps}", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

/** "Pomiary": the latest value of each kind with the change since the previous measurement of that kind. */
@Composable
fun MeasurementsSection(state: TrainerUiState, clientId: String) {
    val part = state.progress?.takeIf { it.clientId == clientId }?.measurements ?: ProgressPart.Loading
    val language = DateFormats.defaultLanguage()
    Column(verticalArrangement = Arrangement.spacedBy(Layout.small)) {
        SectionTitle(tr(Res.string.measurements_title))
        when (part) {
            ProgressPart.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            ProgressPart.NotShared -> SectionNote(tr(Res.string.progress_not_shared))
            ProgressPart.Failed -> SectionNote(tr(Res.string.progress_failed))
            is ProgressPart.Ready -> {
                val byKind = part.items.groupBy { it.kind }.mapValues { (_, values) -> values.sortedByDescending { it.at } }
                if (byKind.isEmpty()) SectionNote(tr(Res.string.measurements_empty)) else WhiteCard {
                    byKind.entries.forEachIndexed { index, (kind, values) ->
                        if (index > 0) HorizontalDivider(Modifier.padding(vertical = Layout.small), color = MaterialTheme.colorScheme.outlineVariant)
                        val latest = values.first()
                        val change = values.getOrNull(1)?.let { latest.valueThousandths - it.valueThousandths }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.medium)) {
                            Column(Modifier.weight(1f)) {
                                Text(measurementLabel(kind), style = MaterialTheme.typography.bodyLarge)
                                Text(DateFormats.date(latest.at.toLocalDateTime(TrainerZone).date, language, "d MMM yyyy"),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("${DateFormats.number(latest.valueThousandths / 1000.0, language)} ${measurementUnit(kind)}", style = MaterialTheme.typography.titleMedium)
                                if (change != null && change != 0L) Text(
                                    (if (change > 0) "+" else "−") + DateFormats.number(kotlin.math.abs(change) / 1000.0, language),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun measurementLabel(kind: String) = when (kind) {
    "BODY_WEIGHT" -> tr(Res.string.measure_weight)
    "WAIST" -> tr(Res.string.measure_waist)
    "HIPS" -> tr(Res.string.measure_hips)
    else -> kind.lowercase().replaceFirstChar { it.titlecase() }
}

private fun measurementUnit(kind: String) = if (kind == "BODY_WEIGHT") "kg" else "cm"

@Composable
private fun SectionNote(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)

// ---------------------------------------------------------------- workout details

/**
 * One workout: a summary hero (sets done of planned, duration, coached or alone), then every exercise with its plan
 * and result set by set. Below-plan and skipped sets carry an icon and a word, never colour alone.
 */
@Composable
fun WorkoutDetailScreen(
    state: TrainerUiState,
    clientId: String,
    workoutId: String,
    onSession: (String) -> Unit,
    onOpenVideo: ((String) -> Unit)?,
    /** Opens a set's video with the set's context (docs/plans/client-technique-video.md §5.2); falls back to [onOpenVideo]. */
    onOpenWorkoutVideo: ((String, VideoOpenContext) -> Unit)? = null,
) {
    val workout = (state.progress?.takeIf { it.clientId == clientId }?.workouts as? ProgressPart.Ready)?.items?.find { it.id == workoutId }
    if (workout == null) {
        Box(Modifier.padding(Layout.gutter)) { EmptyContent(Icons.Outlined.FitnessCenter, tr(Res.string.workout_missing), tr(Res.string.workout_missing_body)) }
        return
    }
    val language = DateFormats.defaultLanguage()
    val comparison = workout.compare()
    val client = state.data?.clients?.find { it.id == clientId }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Layout.gutter).testTag("workout"),
        verticalArrangement = Arrangement.spacedBy(Layout.medium)) {
        HeroCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.medium)) {
                if (client != null) Portrait(client.initials, client.userId, size = 40.dp, ring = true)
                Column(Modifier.weight(1f)) {
                    Text(client?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Color.White)
                    Text(DateFormats.date(workout.startedAt.toLocalDateTime(TrainerZone).date, language).replaceFirstChar { it.titlecase() } + " · " +
                        DateFormats.time(workout.startedAt, TrainerZone.id, language),
                        style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.88f))
                }
            }
            Spacer(Modifier.height(Layout.medium))
            Text(workout.title(), style = MaterialTheme.typography.titleLarge, color = Color.White)
            Spacer(Modifier.height(Layout.small))
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Layout.section)) {
                if (comparison.plannedSets > 0) HeroFigure("${comparison.plannedSetsDone}/${comparison.plannedSets}", tr(Res.string.progress_sets_label))
                else HeroFigure(comparison.setsDone.toString(), tr(Res.string.progress_sets_label))
                workout.duration?.let { HeroFigure(it.inWholeMinutes.toString(), tr(Res.string.progress_minutes_label)) }
            }
            Spacer(Modifier.height(Layout.small))
            Text(tr(if (workout.sessionId != null) Res.string.progress_kind_session else Res.string.progress_kind_solo) +
                (workout.place?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.9f))
        }
        workout.sessionId?.let { id ->
            if (state.data?.sessions?.any { it.id == id } == true) TextButton(onClick = { onSession(id) }) {
                Icon(Icons.Outlined.Event, null, Modifier.size(18.dp)); Spacer(Modifier.width(Layout.small)); Text(tr(Res.string.workout_open_session))
            }
        }
        workout.note?.let { NoteCard(it) }
        val openVideo: ((String, VideoOpenContext) -> Unit)? = onOpenWorkoutVideo ?: onOpenVideo?.let { open -> { id, _ -> open(id) } }
        comparison.exercises.forEach { row ->
            ExerciseCard(row, language, openVideo?.let { open ->
                { mediaId: String, set: LoggedSet ->
                    val sets = row.logged?.sets.orEmpty()
                    open(mediaId, VideoOpenContext(
                        clientName = client?.name.orEmpty(),
                        exerciseName = row.name,
                        setNumber = sets.indexOfFirst { it.id == set.id } + 1,
                        setCount = sets.size,
                        weightGrams = set.weightGrams,
                        reps = set.reps,
                        at = workout.startedAt,
                    ))
                }
            })
        }
        Spacer(Modifier.height(Layout.padding))
    }
}

@Composable
private fun HeroFigure(value: String, label: String) {
    Column {
        Text(value, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold), color = Color.White)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.85f))
    }
}

@Composable
private fun NoteCard(text: String) {
    WhiteCard {
        Row(horizontalArrangement = Arrangement.spacedBy(Layout.small)) {
            Icon(Icons.Outlined.StickyNote2, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ExerciseCard(row: ExerciseComparison, language: String, onOpenVideo: ((String, LoggedSet) -> Unit)?) {
    WhiteCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.small)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
            when (row.outcome) {
                ExerciseOutcome.Added -> OutcomeTag(Icons.Outlined.AddCircleOutline, tr(Res.string.outcome_added), AppColors.changeText)
                ExerciseOutcome.Skipped -> OutcomeTag(Icons.Outlined.RemoveCircleOutline, tr(Res.string.outcome_exercise_skipped), AppColors.warningText)
                ExerciseOutcome.FromPlan -> Unit
            }
        }
        row.planned?.let { plan ->
            Text(tr(Res.string.workout_plan_line, plannedSummary(plan, language)), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(Layout.small))
        var working = 0
        row.sets.forEach { set ->
            val kind = set.logged?.kind ?: set.planned?.kind ?: SetKind.Working
            val label = if (kind == SetKind.Warmup) tr(Res.string.set_warmup_short) else (++working).toString()
            // Read with the number shown on the row ("Nagranie serii 3, Przysiad").
            SetLine(label, if (row.outcome == ExerciseOutcome.Added) set.copy(outcome = SetOutcome.AsPlanned) else set, language,
                videoLabel = tr(Res.string.workout_video_of_set, label, row.name), onOpenVideo = onOpenVideo)
        }
        row.logged?.note?.let { Spacer(Modifier.height(Layout.tiny)); Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** One set: its number (or W for warm-up), the result and the plan, how it went, RPE and the video. */
@Composable
private fun SetLine(label: String, set: SetComparison, language: String, videoLabel: String, onOpenVideo: ((String, LoggedSet) -> Unit)?) {
    val logged = set.logged
    val result = logged?.takeIf { it.done }?.let { setText(it.weightGrams, it.reps, it.durationSeconds, it.distanceMeters, language) }
    val plan = set.planned?.let { setText(it.weightGrams, it.repsMin, it.durationSeconds, it.distanceMeters, language, it.repsMax) }
    val outcome: Pair<ImageVector, String>? = when (set.outcome) {
        SetOutcome.Below -> Icons.Outlined.SouthEast to tr(Res.string.outcome_below)
        SetOutcome.Above -> Icons.Outlined.NorthEast to tr(Res.string.outcome_above)
        SetOutcome.Skipped -> Icons.Outlined.Remove to tr(Res.string.outcome_skipped)
        SetOutcome.Extra -> Icons.Outlined.Add to tr(Res.string.outcome_extra)
        SetOutcome.AsPlanned -> null
    }
    val tint = when (set.outcome) {
        SetOutcome.Below, SetOutcome.Skipped -> AppColors.warningText
        SetOutcome.Above -> AppColors.success
        SetOutcome.Extra -> AppColors.changeText
        SetOutcome.AsPlanned -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Layout.medium)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(result ?: "—", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (result == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            val details = listOfNotNull(
                plan?.takeIf { set.outcome != SetOutcome.AsPlanned }?.let { tr(Res.string.set_plan_was, it) },
                logged?.rpe?.let { "RPE " + DateFormats.number(it, language) },
            )
            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (outcome != null) OutcomeTag(outcome.first, outcome.second, tint)
        else if (set.planned != null) Icon(Icons.Outlined.Check, tr(Res.string.outcome_as_planned), Modifier.size(18.dp), tint = AppColors.success)
        val video = logged?.videoId
        if (video != null && onOpenVideo != null) SetVideoButton(video, videoLabel) { onOpenVideo(video, logged) }
        else if (video != null) Icon(Icons.Outlined.Videocam, tr(Res.string.workout_video), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A set's technique video in the workout history: its preview frame (or a camera icon) as a 48 dp tap target, read
 * as "Nagranie serii 3, Martwy ciąg". Playback happens on the review screen, only when the media is READY.
 */
@Composable
private fun SetVideoButton(mediaId: String, label: String, onClick: () -> Unit) {
    val thumbnail = rememberVideoThumbnail(mediaId)
    val openLabel = tr(Res.string.workout_open_video)
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.brandStrong.copy(alpha = 0.10f))
            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (thumbnail != null) {
            Image(thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Icon(Icons.Outlined.PlayCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        } else {
            Icon(Icons.Outlined.Videocam, contentDescription = null, tint = AppColors.brandStrong)
        }
    }
}

@Composable
private fun OutcomeTag(icon: ImageVector, text: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Icon(icon, null, Modifier.size(16.dp), tint = tint)
        Text(text, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

/** "4 × 5 · 90 kg" when the working sets are alike, otherwise each set ("90×5, 90×5, 85×6"). */
private fun plannedSummary(plan: PlannedExercise, language: String): String {
    val working = plan.sets.filter { it.kind != SetKind.Warmup }.ifEmpty { plan.sets }
    val texts = working.map { setText(it.weightGrams, it.repsMin, it.durationSeconds, it.distanceMeters, language, it.repsMax, spaced = false) }
    val first = working.firstOrNull() ?: return ""
    return if (texts.distinct().size == 1) {
        val amount = repsText(first.repsMin, first.repsMax) ?: first.durationSeconds?.let { "$it s" } ?: first.distanceMeters?.let { "$it m" }
        listOfNotNull(
            amount?.let { "${working.size} × $it" } ?: "${working.size}",
            first.weightGrams?.let { "${kg(it, language)} kg" },
            first.durationSeconds?.takeIf { first.repsMin != null || first.repsMax != null }?.let { "$it s" },
        ).joinToString(" · ")
    } else texts.joinToString(", ")
}

private fun repsText(min: Int?, max: Int?) = when {
    min == null && max == null -> null
    min != null && max != null && max != min -> "$min–$max"
    else -> (min ?: max).toString()
}

/** A set as "90 × 5", "8 kg × 15", "45 s", "400 m"; [repsMax] gives a planned range. */
private fun setText(weightGrams: Int?, reps: Int?, seconds: Int?, meters: Int?, language: String, repsMax: Int? = null, spaced: Boolean = true): String {
    val sep = if (spaced) " × " else "×"
    val r = repsText(reps, repsMax)
    return listOfNotNull(
        when {
            weightGrams != null && r != null -> "${kg(weightGrams, language)} kg$sep$r"
            weightGrams != null -> "${kg(weightGrams, language)} kg"
            r != null -> "× $r"
            else -> null
        },
        seconds?.let { if (it >= 120) "${(it / 60.0).roundToInt()} min" else "$it s" },
        meters?.let { "$it m" },
    ).joinToString(" · ").ifEmpty { "✓" }
}

private fun kg(grams: Int, language: String) = DateFormats.number(grams / 1000.0, language)

/** "Push A · Dzień 1"; just the name when the plan day adds nothing ("Dzień A"). */
private fun WorkoutResult.title(): String =
    planDayName?.takeIf { it.isNotBlank() && !name.contains(it, ignoreCase = true) }?.let { "$name · $it" } ?: name
