package com.trainingapp.feature.workoutlogging.logger

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trainingapp.contract.exercise.TrackingType
import com.trainingapp.domain.common.AppLanguage
import com.trainingapp.domain.common.IdGenerator
import com.trainingapp.domain.common.TimeSource
import com.trainingapp.domain.exercise.Exercise
import com.trainingapp.domain.exercise.ExerciseRepository
import com.trainingapp.domain.media.MediaAsset
import com.trainingapp.domain.media.MediaRepository
import com.trainingapp.domain.media.VideoProblem
import com.trainingapp.domain.workout.CurrentClient
import com.trainingapp.domain.workout.PreviousPerformance
import com.trainingapp.domain.workout.RestAlarmCommand
import com.trainingapp.domain.workout.RestAlarmPlanner
import com.trainingapp.domain.workout.SendTechniqueVideo
import com.trainingapp.domain.workout.SetField
import com.trainingapp.domain.workout.SetLog
import com.trainingapp.domain.workout.TechniqueVideoContext
import com.trainingapp.domain.workout.TechniqueVideoOutbox
import com.trainingapp.domain.workout.TodayWorkout
import com.trainingapp.domain.workout.TodayWorkoutSource
import com.trainingapp.domain.workout.WorkoutLog
import com.trainingapp.domain.workout.WorkoutLogReducer
import com.trainingapp.domain.workout.WorkoutRepository
import com.trainingapp.domain.workout.setFields
import com.trainingapp.feature.workoutbuilder.common.ExercisePickerCoordinator
import com.trainingapp.feature.workoutbuilder.media.VideoPickResult
import com.trainingapp.feature.workoutlogging.rest.RestAlarm
import com.trainingapp.feature.workoutlogging.rest.RestTimerNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class LivePhase { Loading, LoadFailed, NoPlan, NotStarted, Active }

/** A set field the client is typing into. */
data class FieldKey(val setId: String, val field: SetField)

sealed interface LiveDialog {
    data class ConfirmFinish(val uncheckedSets: Int) : LiveDialog
    data object ConfirmDiscard : LiveDialog

    /** Removing an exercise that already has ticked sets loses them, so it is confirmed. */
    data class ConfirmRemoveExercise(val exerciseEntryId: String, val completedSets: Int) : LiveDialog

    /** "Dodaj nagranie": which set of the current exercise the video is for, and camera or gallery. */
    data class AddVideo(val exerciseEntryId: String, val setId: String) : LiveDialog

    /** A set has at most one video (decision V2): replacing it is confirmed before the picker opens. */
    data class ConfirmReplaceVideo(val exerciseEntryId: String, val setId: String, val setNumber: Int, val source: VideoSource) : LiveDialog

    /** One line before the first system prompt for notifications. */
    data object NotificationRationale : LiveDialog
}

/** Where the technique video comes from. */
enum class VideoSource { Camera, Gallery }

sealed interface LiveMessage {
    data object Restored : LiveMessage

    /** The server accepted the chat message. */
    data object VideoSent : LiveMessage

    /** The video is linked to the set and stored; it reaches the trainer when the device is online. Never "sent". */
    data object VideoQueued : LiveMessage
    data class VideoRejected(val problem: VideoProblem) : LiveMessage
    data object VideoUnreadable : LiveMessage
    data object VideoFailed : LiveMessage

    /** Notifications were denied: the in-app timer still works. Shown once, with a link to the settings. */
    data object NotificationsDenied : LiveMessage
}

data class LiveWorkoutUiState(
    val phase: LivePhase = LivePhase.Loading,
    val today: TodayWorkout? = null,
    val log: WorkoutLog? = null,
    val exercises: Map<String, Exercise> = emptyMap(),
    /** "Poprzednio" per exercise id. */
    val previous: Map<String, SetLog> = emptyMap(),
    /** Text being typed, kept as typed ("82,") until it can be read. */
    val drafts: Map<FieldKey, String> = emptyMap(),
    val invalid: Set<FieldKey> = emptySet(),
    /** Media on this device by id: technique videos of sets and exercise demo videos. */
    val media: Map<String, MediaAsset> = emptyMap(),
    /** A write to the device is in progress. */
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
    val starting: Boolean = false,
    val importingVideo: Boolean = false,
    /** The set the next picked video is for, chosen in [LiveDialog.AddVideo]. */
    val videoTargetSetId: String? = null,
    /** The client has no trainer: "Dodaj nagranie" is replaced by a hint. */
    val noTrainer: Boolean = false,
    val dialog: LiveDialog? = null,
    val message: LiveMessage? = null,
    val languageTag: String = "pl",
) {
    fun exerciseName(exerciseId: String): String = exercises[exerciseId]?.name(languageTag).orEmpty()
}

sealed interface LiveWorkoutEvent {
    data class OpenSummary(val workoutLogId: String) : LiveWorkoutEvent
    data object Exit : LiveWorkoutEvent

    /** Ask the platform for notification permission (the UI owns the system prompt). */
    data object RequestNotificationPermission : LiveWorkoutEvent

    /** Open the exercise library in pick mode; the selection comes back through [ExercisePickerCoordinator]. */
    data class PickExercises(val requestKey: String) : LiveWorkoutEvent

    /** Open the camera or the gallery (the UI owns the platform picker); the result comes back to [LiveWorkoutViewModel.onVideoPicked]. */
    data class PickVideo(val source: VideoSource) : LiveWorkoutEvent
}

/**
 * A1 "Trening na żywo". Every change goes through [WorkoutLogReducer] and is written to the device at once, so the
 * workout survives process death. The rest timer is the stored end time; the notification follows [RestAlarmPlanner].
 */
class LiveWorkoutViewModel(
    private val workouts: WorkoutRepository,
    private val todaySource: TodayWorkoutSource,
    private val exerciseRepository: ExerciseRepository,
    private val media: MediaRepository,
    private val outbox: TechniqueVideoOutbox,
    private val client: CurrentClient,
    private val notifier: RestTimerNotifier,
    private val time: TimeSource,
    private val ids: IdGenerator,
    language: AppLanguage,
    private val picker: ExercisePickerCoordinator = ExercisePickerCoordinator(),
) : ViewModel() {

    private val _state = MutableStateFlow(LiveWorkoutUiState(languageTag = language.current()))
    val state: StateFlow<LiveWorkoutUiState> = _state.asStateFlow()

    private val _events = Channel<LiveWorkoutEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val writes = Mutex()
    private val pendingSaves = Channel<WorkoutLog>(Channel.CONFLATED)
    private var discarded = false
    private var permissionAsked = false

    /** Whether the system already allows notifications; reported by the screen. */
    private var notificationsGranted = true
    private var loadJob: Job? = null

    /** The client's stored workouts, for "Poprzednio" of exercises added while logging. */
    private var history: List<WorkoutLog> = emptyList()

    private val sendVideo = SendTechniqueVideo(media, outbox, client)

    init {
        viewModelScope.launch {
            for (log in pendingSaves) {
                val ok = runCatching { writes.withLock { if (!discarded) workouts.save(log) } }
                    .onFailure { if (it is CancellationException) throw it }
                    .isSuccess
                _state.update { it.copy(saving = !pendingSaves.isEmpty, saveFailed = !ok) }
            }
        }
        viewModelScope.launch {
            // Technique videos linked to sets and the trainer's exercise demo videos.
            media.observeAll().collect { assets -> _state.update { s -> s.copy(media = assets) } }
        }
        viewModelScope.launch {
            // Exercises picked in the library for this workout ("Dodaj ćwiczenie").
            picker.results.collect { consumePicked() }
        }
        load()
    }

    fun load() {
        loadJob?.cancel()
        _state.update { it.copy(phase = LivePhase.Loading) }
        loadJob = viewModelScope.launch {
            try {
                val active = workouts.getActive(client.clientId)
                val today = if (active == null) todaySource.today(client.clientId) else null
                val exerciseIds = active?.exercises?.map { it.exerciseId } ?: today?.day?.exercises?.map { it.exerciseId }.orEmpty()
                val exercises = exerciseIds.distinct().mapNotNull { exerciseRepository.getExercise(it) }.associateBy { it.id }
                val history = workouts.history(client.clientId).also { history = it }
                val previous = exerciseIds.distinct().mapNotNull { id ->
                    PreviousPerformance.lastWorkingSet(id, history, excludeWorkoutId = active?.id)?.let { id to it }
                }.toMap()
                // A workout ended in the summary but not saved there resumes here.
                val restored = active?.let { if (it.finishedAtEpochMs != null) WorkoutLogReducer.resume(it) else it }
                _state.update {
                    it.copy(
                        phase = when {
                            restored != null -> LivePhase.Active
                            today != null -> LivePhase.NotStarted
                            else -> LivePhase.NoPlan
                        },
                        log = restored,
                        today = today,
                        exercises = exercises,
                        previous = previous,
                        message = if (restored != null) LiveMessage.Restored else null,
                        noTrainer = client.hasNoTrainer,
                    )
                }
                if (restored != null) {
                    if (restored != active) enqueueSave(restored)
                    applyAlarm(RestAlarmPlanner.onRestore(restored, time.nowEpochMs()), restored)
                    consumePicked()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = LivePhase.LoadFailed) }
            }
        }
    }

    /** The screen is shown again, e.g. back from the summary. */
    fun onScreenShown() {
        val log = _state.value.log ?: return
        if (log.finishedAtEpochMs != null && !log.isFinished) mutateLog { WorkoutLogReducer.resume(it) }
    }

    fun start() {
        val s = _state.value
        val today = s.today ?: return
        if (s.starting || s.log != null) return
        _state.update { it.copy(starting = true) }
        val trackingTypes = s.exercises.mapValues { it.value.trackingType } +
            today.day.exercises.map { it.exerciseId }.filterNot { it in s.exercises }.associateWith { TrackingType.WEIGHT_REPS }
        val log = WorkoutLogReducer.startFromPlan(
            id = ids.newId(),
            clientId = client.clientId,
            name = today.day.name.ifBlank { today.planVersion.body.name },
            planVersionId = today.planVersion.id,
            day = today.day,
            trackingTypes = trackingTypes,
            nowEpochMs = time.nowEpochMs(),
            ids = ids,
            sessionId = today.sessionId,
            place = today.place,
        )
        _state.update { it.copy(phase = LivePhase.Active, log = log, starting = false) }
        enqueueSave(log)
    }

    /**
     * Starts an independent workout without a plan (D6), as in Strong: it starts empty and exercises are added while
     * logging. Also offered when today has a plan. [name] is the localized default name.
     */
    fun startEmpty(name: String) {
        val s = _state.value
        if (s.starting || s.log != null || s.phase == LivePhase.Loading || s.phase == LivePhase.LoadFailed) return
        val log = WorkoutLogReducer.startEmpty(id = ids.newId(), clientId = client.clientId, name = name, nowEpochMs = time.nowEpochMs())
        _state.update { it.copy(phase = LivePhase.Active, log = log) }
        enqueueSave(log)
        onAddExerciseClick()
    }

    /** "Dodaj ćwiczenie": opens the library picker for this workout. */
    fun onAddExerciseClick() {
        val log = _state.value.log ?: return
        viewModelScope.launch { _events.send(LiveWorkoutEvent.PickExercises(pickRequestKey(log.id))) }
    }

    fun onRemoveExerciseClick(exerciseEntryId: String) {
        val exercise = _state.value.log?.exercise(exerciseEntryId) ?: return
        val done = exercise.completedSets.size
        if (done > 0) {
            _state.update { it.copy(dialog = LiveDialog.ConfirmRemoveExercise(exerciseEntryId, done)) }
        } else {
            removeExercise(exerciseEntryId)
        }
    }

    fun confirmRemoveExercise() {
        val dialog = _state.value.dialog as? LiveDialog.ConfirmRemoveExercise ?: return
        _state.update { it.copy(dialog = null) }
        removeExercise(dialog.exerciseEntryId)
    }

    private fun removeExercise(exerciseEntryId: String) {
        val setIds = _state.value.log?.exercise(exerciseEntryId)?.sets?.map { it.id }?.toSet().orEmpty()
        _state.update { s -> s.copy(drafts = s.drafts.filterKeys { it.setId !in setIds }, invalid = s.invalid.filterNot { it.setId in setIds }.toSet()) }
        mutateLog { WorkoutLogReducer.removeExercise(it, exerciseEntryId) }
    }

    /** Adds the exercises picked for the current workout, once. */
    private fun consumePicked() {
        val log = _state.value.log ?: return
        val picked = picker.consume(pickRequestKey(log.id)) ?: return
        viewModelScope.launch {
            try {
                val known = _state.value.exercises
                val loaded = picked.distinct().filterNot { it in known }.mapNotNull { exerciseRepository.getExercise(it) }.associateBy { it.id }
                val exercises = known + loaded
                val previous = picked.distinct().filterNot { it in _state.value.previous }.mapNotNull { id ->
                    PreviousPerformance.lastWorkingSet(id, history, excludeWorkoutId = log.id)?.let { id to it }
                }.toMap()
                _state.update { it.copy(exercises = it.exercises + loaded, previous = it.previous + previous) }
                mutateLog { current ->
                    WorkoutLogReducer.addExercises(current, picked, exercises.mapValues { it.value.trackingType }, ids)
                }
                runCatching { exerciseRepository.markUsed(picked) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The library could not be read: add them with the default tracking type rather than lose the pick.
                mutateLog { current -> WorkoutLogReducer.addExercises(current, picked, emptyMap(), ids) }
            }
        }
    }

    fun onFieldChange(setId: String, field: SetField, text: String) {
        val log = _state.value.log ?: return
        val key = FieldKey(setId, field)
        when (val result = WorkoutLogReducer.edit(log, setId, field, text)) {
            is WorkoutLogReducer.EditResult.Changed -> {
                _state.update { it.copy(drafts = it.drafts + (key to text), invalid = it.invalid - key) }
                persist(result.log)
            }
            WorkoutLogReducer.EditResult.Invalid ->
                _state.update { it.copy(drafts = it.drafts + (key to text), invalid = it.invalid + key) }
        }
    }

    fun onToggleSet(setId: String) {
        val log = _state.value.log ?: return
        val exercise = log.exerciseOfSet(setId) ?: return
        val set = log.set(setId) ?: return
        if (!set.isCompleted && !WorkoutLogReducer.canComplete(exercise, set)) {
            // Point at the missing values instead of silently ignoring the tap.
            val missing = exercise.trackingType.setFields.filter { WorkoutFormatsCheck.isMissing(set, it) }.map { FieldKey(setId, it) }
            _state.update { it.copy(invalid = it.invalid + missing) }
            return
        }
        val updated = WorkoutLogReducer.toggleComplete(log, setId, time.nowEpochMs())
        persist(updated)
        if (updated.rest != null && updated.rest != log.rest) maybeAskForNotifications()
    }

    fun onAddSet(exerciseEntryId: String) = mutateLog { WorkoutLogReducer.addSet(it, exerciseEntryId, ids.newId()) }

    fun onRemoveSet(setId: String) {
        _state.update { s -> s.copy(drafts = s.drafts.filterKeys { it.setId != setId }, invalid = s.invalid.filterNot { it.setId == setId }.toSet()) }
        mutateLog { WorkoutLogReducer.removeSet(it, setId) }
    }

    fun onSelectExercise(index: Int) = mutateLog { WorkoutLogReducer.selectExercise(it, index) }

    fun onAdjustRest(deltaSeconds: Int) = mutateLog { WorkoutLogReducer.adjustRest(it, deltaSeconds, time.nowEpochMs()) }

    fun onSkipRest() = mutateLog { WorkoutLogReducer.skipRest(it) }

    /** The in-app bar reached zero while the app is open: it gives the feedback, so the notification is cancelled. */
    fun onRestEnded() {
        val log = _state.value.log ?: return
        val rest = log.rest ?: return
        if (!rest.isOver(time.nowEpochMs())) return
        applyAlarm(RestAlarmPlanner.onEndedInForeground(log), log)
        val cleared = WorkoutLogReducer.skipRest(log)
        _state.update { it.copy(log = cleared) }
        enqueueSave(cleared)
    }

    fun onFinishClick() {
        val log = _state.value.log ?: return
        // Nothing logged: there is nothing to summarize, so finishing means discarding.
        if (log.exercises.isEmpty()) {
            _state.update { it.copy(dialog = LiveDialog.ConfirmDiscard) }
            return
        }
        val unchecked = log.allSets.count { !it.isCompleted }
        if (unchecked > 0) _state.update { it.copy(dialog = LiveDialog.ConfirmFinish(unchecked)) } else confirmFinish()
    }

    fun confirmFinish() {
        val log = _state.value.log ?: return
        val ended = WorkoutLogReducer.end(log, time.nowEpochMs())
        _state.update { it.copy(dialog = null, log = ended) }
        // Replaces any older queued write, so the ended workout is the last one written.
        pendingSaves.trySend(ended)
        applyAlarm(RestAlarmPlanner.onChange(log, ended, time.nowEpochMs()), ended)
        viewModelScope.launch {
            // The summary reads the stored workout, so it is written before navigating.
            val ok = runCatching { writes.withLock { workouts.save(ended) } }.isSuccess
            if (ok) _events.send(LiveWorkoutEvent.OpenSummary(ended.id)) else _state.update { it.copy(saveFailed = true) }
        }
    }

    fun onDiscardClick() = _state.update { it.copy(dialog = LiveDialog.ConfirmDiscard) }

    fun confirmDiscard() {
        val log = _state.value.log ?: return
        discarded = true
        _state.update { it.copy(dialog = null) }
        notifier.cancel(log.id)
        viewModelScope.launch {
            writes.withLock { runCatching { workouts.delete(log.id) } }
            _events.send(LiveWorkoutEvent.Exit)
        }
    }

    fun dismissDialog() = _state.update { it.copy(dialog = null) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun onNotificationRationaleAccepted() {
        _state.update { it.copy(dialog = null) }
        viewModelScope.launch { _events.send(LiveWorkoutEvent.RequestNotificationPermission) }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        notificationsGranted = granted
        if (!granted) _state.update { it.copy(message = LiveMessage.NotificationsDenied) }
    }

    /** The screen reports whether notifications are already allowed, so the client is asked at most once. */
    fun onNotificationPermissionKnown(granted: Boolean) {
        notificationsGranted = granted
    }

    /** The set a technique video belongs to by default: the last ticked set of the current exercise, else its current set. */
    fun videoTargetSetId(log: WorkoutLog): String? {
        val exercise = log.currentExercise ?: return null
        return exercise.sets.lastOrNull { it.isCompleted }?.id ?: exercise.currentSet?.id ?: exercise.sets.firstOrNull()?.id
    }

    /** "+ Dodaj nagranie": opens the sheet with the default set selected. */
    fun onAddVideoClick() {
        val log = _state.value.log ?: return
        if (_state.value.importingVideo) return
        val exercise = log.currentExercise ?: return
        val setId = videoTargetSetId(log) ?: return
        _state.update { it.copy(dialog = LiveDialog.AddVideo(exercise.id, setId), noTrainer = client.hasNoTrainer) }
    }

    /** A set chip in the sheet. */
    fun onVideoTargetSet(setId: String) {
        val dialog = _state.value.dialog as? LiveDialog.AddVideo ?: return
        if (_state.value.log?.exercise(dialog.exerciseEntryId)?.sets?.any { it.id == setId } != true) return
        _state.update { it.copy(dialog = dialog.copy(setId = setId)) }
    }

    /** Camera or gallery in the sheet. A set that already has a video asks before it is replaced. */
    fun onVideoSourceClick(source: VideoSource) {
        val dialog = _state.value.dialog as? LiveDialog.AddVideo ?: return
        val exercise = _state.value.log?.exercise(dialog.exerciseEntryId) ?: return
        val index = exercise.sets.indexOfFirst { it.id == dialog.setId }
        if (index < 0) return
        if (exercise.sets[index].techniqueMediaId != null) {
            _state.update { it.copy(dialog = LiveDialog.ConfirmReplaceVideo(dialog.exerciseEntryId, dialog.setId, index + 1, source)) }
        } else {
            launchPicker(dialog.setId, source)
        }
    }

    fun confirmReplaceVideo() {
        val dialog = _state.value.dialog as? LiveDialog.ConfirmReplaceVideo ?: return
        launchPicker(dialog.setId, dialog.source)
    }

    /** Back from the replace question to the sheet, with the same set. */
    fun cancelReplaceVideo() {
        val dialog = _state.value.dialog as? LiveDialog.ConfirmReplaceVideo ?: return
        _state.update { it.copy(dialog = LiveDialog.AddVideo(dialog.exerciseEntryId, dialog.setId)) }
    }

    private fun launchPicker(setId: String, source: VideoSource) {
        _state.update { it.copy(dialog = null, videoTargetSetId = setId) }
        viewModelScope.launch { _events.send(LiveWorkoutEvent.PickVideo(source)) }
    }

    fun onVideoPicked(result: VideoPickResult) {
        _state.update { it.copy(dialog = null) }
        when (result) {
            VideoPickResult.Cancelled -> Unit
            VideoPickResult.Unreadable -> _state.update { it.copy(message = LiveMessage.VideoUnreadable) }
            is VideoPickResult.Rejected -> _state.update { it.copy(message = LiveMessage.VideoRejected(result.problem)) }
            is VideoPickResult.Picked -> attachVideo(result)
        }
    }

    private fun attachVideo(result: VideoPickResult.Picked) {
        val log = _state.value.log ?: return
        // The set chosen in the sheet; after process death (camera app open) the default rule.
        val setId = _state.value.videoTargetSetId?.takeIf { log.set(it) != null } ?: videoTargetSetId(log) ?: return
        if (_state.value.importingVideo) return
        val exercise = log.exerciseOfSet(setId) ?: return
        val set = log.set(setId) ?: return
        val context = TechniqueVideoContext(
            workoutLogId = log.id,
            exerciseId = exercise.exerciseId,
            exerciseName = _state.value.exerciseName(exercise.exerciseId),
            setNumber = exercise.sets.indexOfFirst { it.id == setId } + 1,
            setCount = exercise.sets.size,
            weightGrams = set.weightGrams,
            reps = set.reps,
            setLogId = setId,
        )
        _state.update { it.copy(importingVideo = true, videoTargetSetId = null) }
        viewModelScope.launch {
            try {
                val outcome = sendVideo(result.video, context) { mediaId -> mutateLog { WorkoutLogReducer.attachTechniqueVideo(it, setId, mediaId) } }
                val message = when (outcome) {
                    is SendTechniqueVideo.Result.Sent -> LiveMessage.VideoSent
                    is SendTechniqueVideo.Result.Queued -> LiveMessage.VideoQueued
                    is SendTechniqueVideo.Result.Rejected -> LiveMessage.VideoRejected(outcome.problem)
                    SendTechniqueVideo.Result.Busy -> null
                }
                _state.update { it.copy(importingVideo = false, message = message ?: it.message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(importingVideo = false, message = LiveMessage.VideoFailed) }
            }
        }
    }

    fun onRetryVideo(mediaId: String) {
        viewModelScope.launch { runCatching { media.retry(mediaId) } }
    }

    private fun maybeAskForNotifications() {
        if (permissionAsked || notificationsGranted) return
        permissionAsked = true
        _state.update { it.copy(dialog = LiveDialog.NotificationRationale) }
    }

    private inline fun mutateLog(change: (WorkoutLog) -> WorkoutLog) {
        val log = _state.value.log ?: return
        persist(change(log))
    }

    private fun persist(updated: WorkoutLog) {
        val before = _state.value.log
        if (before == updated) return
        _state.update { it.copy(log = updated) }
        applyAlarm(RestAlarmPlanner.onChange(before, updated, time.nowEpochMs()), updated)
        enqueueSave(updated)
    }

    private fun enqueueSave(log: WorkoutLog) {
        _state.update { it.copy(saving = true) }
        pendingSaves.trySend(log)
    }

    private fun applyAlarm(command: RestAlarmCommand, log: WorkoutLog) {
        when (command) {
            RestAlarmCommand.None -> Unit
            is RestAlarmCommand.Cancel -> notifier.cancel(command.workoutLogId)
            is RestAlarmCommand.Schedule -> {
                // "Czas na serię 3: Wyciskanie…": the next unticked set after the rest.
                val exercise = log.exercises.firstOrNull { e -> e.sets.any { !it.isCompleted } }
                val nextSetNumber = exercise?.let { e -> e.currentSet?.let { n -> e.sets.indexOfFirst { it.id == n.id } + 1 } }
                notifier.schedule(
                    RestAlarm(
                        workoutLogId = command.workoutLogId,
                        endsAtEpochMs = command.endsAtEpochMs,
                        nextSetNumber = nextSetNumber,
                        exerciseName = exercise?.let { _state.value.exerciseName(it.exerciseId) }?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }
    }

    override fun onCleared() {
        pendingSaves.close()
        super.onCleared()
    }
}

/** The picker request of one workout's "Dodaj ćwiczenie". Distinct from the plan editor's keys. */
internal fun pickRequestKey(workoutLogId: String) = "live-workout|$workoutLogId"

/** Which required values a set is missing. */
internal object WorkoutFormatsCheck {
    fun isMissing(set: SetLog, field: SetField): Boolean = when (field) {
        SetField.WEIGHT -> set.weightGrams == null
        SetField.REPS -> (set.reps ?: 0) <= 0
        SetField.RPE -> false
        SetField.DURATION -> (set.durationSeconds ?: 0) <= 0
        SetField.DISTANCE -> (set.distanceMeters ?: 0) <= 0
    }
}
