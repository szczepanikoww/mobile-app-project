package pl.trainer.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.*
import kotlin.time.Instant
import pl.trainer.data.DemoTrainerRepository
import pl.trainer.domain.*

/** The trainer's four tabs (docs/plans/trainer-redesign.md). Plans are rendered by the app's workout builder. */
enum class Destination { Start, Calendar, Clients, Plans }
enum class ClientFilter { All, Overdue }
enum class ClientTab { Current, Archive }
enum class CalendarMode { Day, Week }
sealed interface Route {
    data object Main : Route
    data class SessionDetail(val id: String) : Route
    /** B4: an open booking or reschedule request. */
    data class RequestDetail(val id: String) : Route
    data class ClientDetail(val id: String) : Route
    data class SessionEditor(val sessionId: String? = null, val clientId: String? = null) : Route
    data object Availability : Route
    data class NoteEditor(val clientId: String) : Route
    data class ClientInformationEditor(val clientId: String) : Route
    /** Start: every open booking and reschedule request, each with Accept / Reject. */
    data object Requests : Route
    /** Start: past sessions, newest first, with attendance to mark. */
    data object History : Route
    /** Start: this week's payments. */
    data object Payments : Route
    /** A trainee's logged workout: plan and result side by side. */
    data class Workout(val clientId: String, val workoutId: String) : Route
}

/** The trainer's permanent invite link in the invite sheet. */
data class InviteState(val link: InviteLink? = null, val loading: Boolean = false, val failure: Failure? = null)

/** "Płatności w tym tygodniu" on Start. */
data class WeekPaymentsState(
    val summary: pl.trainerapp.feature.trainerfinance.model.FinanceSummary? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

data class TrainerUiState(
    val data: TrainerDashboard? = null,
    val loading: Boolean = true,
    val failure: Failure? = null,
    val actionFailure: Failure? = null,
    val saved: Boolean = false,
    val submitting: Boolean = false,
    val scenario: DemoScenario = DemoScenario.Normal,
    val destination: Destination = Destination.Start,
    val routes: List<Route> = listOf(Route.Main),
    val selectedDate: LocalDate = DemoDate,
    val calendarMode: CalendarMode = CalendarMode.Day,
    val search: String = "",
    val clientFilter: ClientFilter = ClientFilter.All,
    val clientTab: ClientTab = ClientTab.Current,
    val informationClientId: String? = null,
    val clientInformation: ClientInformation? = null,
    val informationLoading: Boolean = false,
    val informationFailure: Failure? = null,
    val review: RequestReview? = null,
    val reviewLoading: Boolean = false,
    val reviewFailure: Failure? = null,
    /** Whether the trainer may edit client information; the client owns it when this is false (TB1). */
    val canEditClientInformation: Boolean = true,
    val invite: InviteState = InviteState(),
    val payments: WeekPaymentsState = WeekPaymentsState(),
    /** Results of the trainee whose card is open (workouts, records, measurements). */
    val progress: ClientProgress? = null,
) {
    val route get() = routes.last()
    /** The server's date for the trainer; the fixed preview date in the demo. Never the device clock. */
    val today: LocalDate get() = data?.today ?: DemoDate
    val offline get() = scenario == DemoScenario.Offline
    val visibleClients get() = data?.clients.orEmpty().filter {
        it.active == (clientTab == ClientTab.Current) && it.name.searchKey().contains(search.searchKey()) && when (clientFilter) {
            ClientFilter.All -> true
            ClientFilter.Overdue -> it.hasOverduePayment
        }
    }

    /** The server's time of the last answer; "next" and "past" sessions are split by it, never by the device clock. */
    val now: Instant? get() = data?.now

    /** Open booking and reschedule requests from clients, soonest first (Start, "Wymaga reakcji"). */
    val openRequests: List<Session> get() = data?.sessions.orEmpty().filter { it.isOpenRequest() }.sortedBy { it.calendarStart }

    /** The confirmed session in progress or the next one to start. */
    val nextSession: Session? get() {
        val at = now ?: return null
        return data?.sessions.orEmpty().filter { it.isActive() && it.end > at }.minByOrNull { it.start }
    }

    /** Past sessions for "Historia sesji": ended confirmed ones (attendance to mark), completed and no-shows. */
    val pastSessions: List<Session> get() {
        val at = now ?: return emptyList()
        return data?.sessions.orEmpty().filter {
            it.end <= at && (it.status == SessionStatus.Confirmed || it.status == SessionStatus.Completed || it.status == SessionStatus.NoShow)
        }.sortedByDescending { it.start }
    }

    /** Technique videos waiting for the trainer's reply, oldest first. */
    val pendingVideos: List<PendingVideo> get() = data?.pendingVideos.orEmpty()

    /** Everything "Wymaga reakcji" counts: open requests and unanswered technique videos. */
    val attentionCount: Int get() = openRequests.size + pendingVideos.size

    /** Past sessions whose attendance is not marked yet. */
    val unmarkedSessions: List<Session> get() = pastSessions.filter { it.status == SessionStatus.Confirmed }
}

/**
 * [invites] and [finance] are optional so previews and tests can run without them: the invite sheet and the weekly
 * payments widget then show their unavailable state.
 */
class TrainerViewModel(
    private val repository: TrainerRepository,
    private val invites: InviteLinkSource? = null,
    private val finance: pl.trainerapp.feature.trainerfinance.TrainerFinanceRepository? = null,
) : ViewModel() {
    private val mutableState = MutableStateFlow(TrainerUiState(canEditClientInformation = repository.canEditClientInformation))
    val state = mutableState.asStateFlow()
    private var loadingJob: Job? = null
    private var informationJob: Job? = null
    private var reviewJob: Job? = null
    private var inviteJob: Job? = null
    private var paymentsJob: Job? = null
    private var progressJob: Job? = null

    init { reload() }

    /** Loads the week's payments for Start; a failure leaves the rest of the screen usable. */
    fun loadPayments() {
        val source = finance ?: return
        paymentsJob?.cancel()
        mutableState.update { it.copy(payments = it.payments.copy(loading = true, failed = false)) }
        paymentsJob = viewModelScope.launch {
            try {
                val snapshot = source.load(pl.trainerapp.feature.trainerfinance.model.FinancePeriod.Week)
                mutableState.update { it.copy(payments = WeekPaymentsState(snapshot.summary)) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(payments = it.payments.copy(loading = false, failed = true)) }
            }
        }
    }

    /** Loads the permanent invite link (created on first use), or with [regenerate] replaces it with a new one. */
    fun loadInvite(regenerate: Boolean = false) {
        val source = invites ?: run {
            mutableState.update { it.copy(invite = InviteState(failure = Failure.Load)) }
            return
        }
        if (state.value.invite.loading) return
        inviteJob?.cancel()
        mutableState.update { it.copy(invite = it.invite.copy(loading = true, failure = null)) }
        inviteJob = viewModelScope.launch {
            try {
                val link = if (regenerate) source.regenerate() else source.current()
                mutableState.update { it.copy(invite = InviteState(link)) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(invite = it.invite.copy(loading = false, failure = (e as? TrainerException)?.failure ?: Failure.Load)) }
            }
        }
    }

    fun reload() {
        loadingJob?.cancel()
        mutableState.update { it.copy(loading = true, failure = null, actionFailure = null) }
        if (state.value.scenario == DemoScenario.Loading) return
        loadingJob = viewModelScope.launch {
            try {
                val data = repository.load()
                // The calendar opens on the server's today; a date the trainer chose stays.
                mutableState.update { it.copy(data = data, loading = false,
                    selectedDate = if (it.selectedDate == it.today) data.today ?: it.selectedDate else it.selectedDate) }
                loadPayments()
            } catch (e: TrainerException) {
                mutableState.update { it.copy(data = null, loading = false, failure = e.failure) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(data = null, loading = false, failure = Failure.Load) }
            }
        }
    }

    /** Reloads without the loading state, keeping the current data when it fails (e.g. after a video reply). */
    fun refresh() {
        if (state.value.data == null || state.value.loading) return
        viewModelScope.launch {
            try {
                val data = repository.load()
                mutableState.update { it.copy(data = data) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (_: Exception) { }
        }
    }

    fun scenario(value: DemoScenario) {
        if (state.value.submitting) return
        (repository as? DemoTrainerRepository)?.scenario = value
        informationJob?.cancel()
        mutableState.update { it.copy(scenario = value, routes = listOf(Route.Main), saved = false,
            informationClientId = null, clientInformation = null, informationFailure = null, informationLoading = false) }
        reload()
    }
    fun destination(value: Destination) = mutableState.update { it.copy(destination = value, routes = listOf(Route.Main), actionFailure = null) }
    fun navigate(route: Route) {
        mutableState.update { it.copy(routes = it.routes + route, actionFailure = null, saved = false) }
        when (route) {
            is Route.ClientDetail -> { loadClientInformation(route.id); loadProgress(route.id) }
            is Route.ClientInformationEditor -> if (state.value.informationClientId != route.clientId || state.value.clientInformation == null) loadClientInformation(route.clientId)
            is Route.RequestDetail -> loadReview(route.id)
            else -> Unit
        }
    }
    fun back() {
        if (state.value.submitting) return
        mutableState.update { it.copy(routes = it.routes.dropLast(1).ifEmpty { listOf(Route.Main) }, actionFailure = null) }
        (state.value.route as? Route.ClientDetail)?.let {
            if (state.value.informationClientId != it.id) loadClientInformation(it.id)
            if (state.value.progress?.clientId != it.id) loadProgress(it.id)
        }
    }

    /**
     * Loads the trainee's results for the client card. Each part fails on its own: a trainee may share workouts but
     * not measurements, which shows as "not shared" in that section only.
     */
    fun loadProgress(clientId: String) {
        progressJob?.cancel()
        mutableState.update { it.copy(progress = ClientProgress(clientId)) }
        progressJob = viewModelScope.launch {
            suspend fun <T> part(read: suspend () -> List<T>): ProgressPart<T> = try {
                ProgressPart.Ready(read())
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: TrainerException) {
                if (e.failure == Failure.Denied) ProgressPart.NotShared else ProgressPart.Failed
            } catch (_: Exception) { ProgressPart.Failed }
            val workouts = part { repository.clientWorkouts(clientId) }
            mutableState.update { if (it.progress?.clientId == clientId) it.copy(progress = it.progress.copy(workouts = workouts)) else it }
            val records = part { repository.clientRecords(clientId) }
            val measurements = part { repository.clientMeasurements(clientId) }
            mutableState.update {
                if (it.progress?.clientId == clientId) it.copy(progress = it.progress.copy(records = records, measurements = measurements)) else it
            }
        }
    }
    fun date(date: LocalDate) = mutableState.update { it.copy(selectedDate = date) }
    fun mode(mode: CalendarMode) = mutableState.update { it.copy(calendarMode = mode) }
    fun search(query: String) = mutableState.update { it.copy(search = query) }
    fun filter(filter: ClientFilter) = mutableState.update { it.copy(clientFilter = filter) }
    fun clientTab(tab: ClientTab) = mutableState.update { it.copy(clientTab = tab, clientFilter = ClientFilter.All) }
    fun dismissFeedback() = mutableState.update { it.copy(saved = false) }
    fun clearActionFailure() = mutableState.update { it.copy(actionFailure = null) }

    private fun mutate(pop: Boolean = false, action: suspend () -> TrainerDashboard) {
        if (state.value.submitting) return
        mutableState.update { it.copy(submitting = true, actionFailure = null, saved = false) }
        viewModelScope.launch {
            try {
                val data = action()
                mutableState.update {
                    it.copy(data = data, submitting = false, saved = true,
                        routes = if (pop) it.routes.dropLast(1).ifEmpty { listOf(Route.Main) } else it.routes)
                }
            } catch (e: TrainerException) {
                mutableState.update { it.copy(submitting = false, actionFailure = e.failure) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(submitting = false, actionFailure = Failure.Save) }
            }
        }
    }

    fun accept(session: Session) = mutate { repository.acceptRequest(session.id, session.revision) }

    /** Opens an open request in B4, or a confirmed session in the session details. */
    fun openSession(session: Session) = navigate(if (session.isOpenRequest()) Route.RequestDetail(session.id) else Route.SessionDetail(session.id))

    fun openSessionById(id: String) {
        val session = state.value.data?.sessions?.find { it.id == id }
        if (session != null) openSession(session) else navigate(Route.SessionDetail(id))
    }

    fun loadReview(id: String) {
        reviewJob?.cancel()
        mutableState.update { it.copy(review = null, reviewLoading = true, reviewFailure = null) }
        reviewJob = viewModelScope.launch {
            try {
                val review = repository.requestReview(id)
                mutableState.update { it.copy(review = review, reviewLoading = false) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(reviewLoading = false, reviewFailure = (e as? TrainerException)?.failure ?: Failure.Load) }
            }
        }
    }

    /** B4: accepts the request and closes the details. [waiveFee] removes a late-reschedule fee (full waiver, D8). */
    fun acceptRequest(session: Session, waiveFee: Boolean, reason: String) = mutate(pop = true) {
        repository.acceptRequest(session.id, session.revision, if (waiveFee) FeeWaiver(reason.trim().ifBlank { null }) else null)
    }

    /** B4: rejects the request and closes the details. A rejected reschedule keeps the original time. */
    fun rejectRequest(session: Session) = mutate(pop = true) { repository.rejectRequest(session.id, session.revision) }
    fun reject(session: Session) = mutate { repository.rejectRequest(session.id, session.revision) }
    fun cancel(session: Session) = mutate { repository.cancelSession(session.id, session.revision) }
    fun complete(session: Session) = mutate { repository.completeSession(session.id, session.revision) }
    fun removeBlock(id: String) = mutate { repository.removeBlock(id) }

    /** Records that the client did not come. The server decides whether it is allowed yet and any fee. */
    fun noShow(session: Session) = mutate { repository.markNoShow(session.id, session.revision) }

    /** Moves the client to the archive (back to the list) or restores them (the card stays open). */
    fun setArchived(clientId: String, archived: Boolean) {
        mutate(pop = archived) { repository.setArchived(clientId, archived) }
        if (!archived) loadClientInformation(clientId)
    }

    /** Turns a completed session into a no-show or back ([attended]). */
    fun correctAttendance(session: Session, attended: Boolean) = mutate { repository.correctAttendance(session.id, session.revision, attended) }

    /** Saves the trainer's private comment on the session. */
    fun saveSessionComment(sessionId: String, comment: String) = mutate { repository.saveSessionComment(sessionId, comment) }
    fun saveNote(clientId: String, note: String) = mutate(pop = true) { repository.saveNote(clientId, note) }

    fun loadClientInformation(clientId: String) {
        informationJob?.cancel()
        mutableState.update { it.copy(informationClientId = clientId, clientInformation = null, informationLoading = true, informationFailure = null) }
        informationJob = viewModelScope.launch {
            try {
                val information = repository.loadClientInformation(clientId)
                mutableState.update { if (it.informationClientId == clientId) it.copy(clientInformation = information, informationLoading = false) else it }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                val failure = (e as? TrainerException)?.failure ?: Failure.Load
                mutableState.update { if (it.informationClientId == clientId) it.copy(informationLoading = false, informationFailure = failure) else it }
            }
        }
    }

    fun saveClientInformation(clientId: String, birthDate: LocalDate?, weight: String, height: String, goal: String, injuries: String, limitations: String) {
        if (state.value.submitting) return
        fun number(text: String) = text.trim().replace(',', '.').toDoubleOrNull()
        val information = ClientInformation(birthDate, number(weight), number(height), goal.trim(), injuries.trim(), limitations.trim())
        if ((weight.isNotBlank() && information.weightKg == null) || (height.isNotBlank() && information.heightCm == null) || !information.isValidAsOf(state.value.today)) {
            mutableState.update { it.copy(actionFailure = Failure.InvalidClientInfo) }
            return
        }
        mutableState.update { it.copy(submitting = true, actionFailure = null, saved = false) }
        viewModelScope.launch {
            try {
                val saved = repository.saveClientInformation(clientId, information)
                mutableState.update { it.copy(clientInformation = saved, informationClientId = clientId, submitting = false, saved = true,
                    routes = it.routes.dropLast(1).ifEmpty { listOf(Route.Main) }) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(submitting = false, actionFailure = (e as? TrainerException)?.failure ?: Failure.Save) }
            }
        }
    }

    fun saveTime(date: LocalDate, start: String, end: String, clientId: String?, location: String, session: Session? = null, block: Boolean = false) {
        val zone = TimeZone.of("Europe/Warsaw")
        val range = runCatching {
            val from = LocalDateTime(date, LocalTime.parse(start)).toInstant(zone)
            val until = LocalDateTime(date, LocalTime.parse(end)).toInstant(zone)
            require(until > from)
            // Reject spring DST-gap times instead of silently shifting the entered hour.
            require(from.toLocalDateTime(zone).time == LocalTime.parse(start))
            require(until.toLocalDateTime(zone).time == LocalTime.parse(end))
            from to until
        }.getOrNull()
        if (range == null || (!block && session == null && (clientId == null || location.isBlank()))) {
            mutableState.update { it.copy(actionFailure = Failure.InvalidInput) }
            return
        }
        mutate(pop = !block) {
            when {
                block -> repository.addBlock(range.first, range.second)
                session != null -> repository.proposeTime(session.id, session.revision, RescheduleProposal(range.first, range.second, ProposalAuthor.Trainer))
                else -> repository.createSession(clientId!!, range.first, range.second, location)
            }
        }
    }
}
