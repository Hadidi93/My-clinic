package com.myclinic.app.ui.appointments

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.notifications.NotificationRepository
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.data.toDataError
import com.myclinic.app.ui.navigation.BookAppointmentRoute
import com.myclinic.domain.appointment.AppointmentStatus
import com.myclinic.domain.appointment.Diary
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.appointment.VisitType
import com.myclinic.domain.consult.NotificationKind
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientSearch
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class DiaryState(
    val loading: Boolean = true,
    val day: LocalDate = Dates.today(),
    val items: List<DiaryItem> = emptyList(),
    val usualMinutes: Int = 20,
    val error: DataError? = null,
)

/** My appointments, one day at a time. */
class DiaryViewModel(
    private val patients: PatientRepository,
    private val doctors: DoctorRepository,
    private val notifications: NotificationRepository,
) : ViewModel() {
    private val day = MutableStateFlow(Dates.today())
    private val error = MutableStateFlow<DataError?>(null)

    val state: StateFlow<DiaryState> = combine(patients.records, doctors.myProfile, day, error) { records, me, d, e ->
        DiaryState(false, d, Diary.onDay(Diary.all(records, me?.id), d), me?.appointmentMinutes ?: 20, e)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiaryState())

    init {
        viewModelScope.launch {
            notifications.pushReceived.collect { if (it == NotificationKind.APPOINTMENTS_CHANGED) refresh() }
        }
    }

    /** Bookings made by a secretary come from the server; seeing the diary answers the alert about them. */
    fun refresh() {
        patients.startSync()
        viewModelScope.launch {
            notifications.refresh()
            notifications.markRead(
                notifications.notifications.value.filter { it.kind == NotificationKind.APPOINTMENTS_CHANGED }.map { it.id },
            )
        }
    }

    fun onDay(value: LocalDate) { day.value = value }
    fun move(days: Int) = day.update { it.plus(days, DateTimeUnit.DAY) }

    fun setStatus(item: DiaryItem, status: String) {
        if (item.appointment.status == status) return
        run {
            patients.saveChanges(RecordTable.APPOINTMENTS, item.patient.id, item.appointment.id, buildJsonObject { put("status", status) })
        }
    }

    fun setUsualLength(minutes: Int) = run { doctors.setAppointmentMinutes(minutes).getOrThrow() }

    private fun run(action: suspend () -> Unit) {
        error.value = null
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = e.toDataError()
            }
        }
    }
}

data class BookingState(
    val loading: Boolean = true,
    /** Moving an existing appointment: the patient can't be changed. */
    val editing: Boolean = false,
    val notFound: Boolean = false,
    val patient: Patient? = null,
    val query: String = "",
    val matches: List<Patient> = emptyList(),
    /** An ISO instant. */
    val startsAt: String = "",
    val minutes: Int = 20,
    val visitType: String = VisitType.NEW,
    val clashes: List<DiaryItem> = emptyList(),
    val inPast: Boolean = false,
    val showErrors: Boolean = false,
    val askClash: Boolean = false,
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: DataError? = null,
)

/** What the booking form can ask for; the doctor's and the secretary's screens share the form. */
interface BookingActions {
    fun onQuery(text: String)
    fun onPatient(patient: Patient?)
    fun onStart(iso: String)
    fun onMinutes(minutes: Int)
    fun onVisitType(type: String)
    /** Books it; if it overlaps another visit only after [confirmed]. */
    fun save(confirmed: Boolean = false)
    fun dismissClash()
}

/** Booking a visit, or moving one. */
class BookAppointmentViewModel(
    savedStateHandle: SavedStateHandle,
    private val patients: PatientRepository,
    private val doctors: DoctorRepository,
) : ViewModel(), BookingActions {
    private val patientId: String? = savedStateHandle[BookAppointmentRoute::patientId.name]
    private val appointmentId: String? = savedStateHandle[BookAppointmentRoute::appointmentId.name]
    private val day: LocalDate = Dates.localDate(savedStateHandle[BookAppointmentRoute::day.name]) ?: Dates.today()

    private val _state = MutableStateFlow(BookingState(editing = appointmentId != null))
    val state: StateFlow<BookingState> = _state.asStateFlow()
    private var diary: List<DiaryItem> = emptyList()
    private var people: List<Patient> = emptyList()
    private var filled = false

    init {
        viewModelScope.launch {
            combine(patients.records, doctors.myProfile) { records, me -> records to me }.collect { (records, me) ->
                if (me == null) return@collect
                people = records.map { it.patient }.filterNot { it.isDeleted }.sortedBy { it.fullName }
                diary = Diary.all(records, me.id)
                if (!filled) fill(me.appointmentMinutes) else change { it }
            }
        }
    }

    private fun fill(usualMinutes: Int) {
        if (appointmentId != null) {
            // Only my own: a colleague's appointment for a shared patient can't be changed here.
            val item = diary.firstOrNull { it.appointment.id == appointmentId }
            if (item == null) {
                _state.update { it.copy(loading = false, notFound = true) }
                return
            }
            filled = true
            change {
                it.copy(loading = false, notFound = false, patient = item.patient, startsAt = item.appointment.startsAt,
                    minutes = item.appointment.durationMinutes, visitType = item.appointment.visitType)
            }
        } else {
            // A patient added a moment ago may still be on its way into the list.
            val patient = people.firstOrNull { it.id == patientId }
            if (patientId != null && patient == null) return
            filled = true
            change {
                it.copy(loading = false, patient = patient, minutes = usualMinutes,
                    startsAt = Diary.suggestedStart(diary, day, Dates.now()).toString())
            }
        }
    }

    override fun onQuery(text: String) = change { it.copy(query = text) }
    override fun onPatient(patient: Patient?) = change { if (it.editing) it else it.copy(patient = patient, query = "") }
    override fun onStart(iso: String) = change { it.copy(startsAt = iso) }
    override fun onMinutes(minutes: Int) = change { it.copy(minutes = minutes.coerceIn(Diary.MIN_LENGTH, Diary.MAX_LENGTH)) }
    override fun onVisitType(type: String) = change { it.copy(visitType = type) }
    override fun dismissClash() = _state.update { it.copy(askClash = false) }

    override fun save(confirmed: Boolean) {
        val s = _state.value
        val patient = s.patient
        val start = Dates.instant(s.startsAt)
        when {
            s.saving || s.saved -> return
            patient == null || start == null -> { _state.update { it.copy(showErrors = true) }; return }
            s.clashes.isNotEmpty() && !confirmed -> { _state.update { it.copy(askClash = true) }; return }
        }
        checkNotNull(patient)
        val myId = doctors.myProfile.value?.id ?: return
        _state.update { it.copy(saving = true, askClash = false, error = null) }
        viewModelScope.launch {
            try {
                patients.saveChanges(
                    RecordTable.APPOINTMENTS, patient.id, appointmentId,
                    buildJsonObject {
                        put("starts_at", start.toString())
                        put("duration_minutes", s.minutes)
                        put("visit_type", s.visitType)
                        if (appointmentId == null) {
                            put("doctor_id", myId)
                            put("status", AppointmentStatus.BOOKED)
                        } else {
                            // A cancelled or missed visit given a new time is booked again.
                            val old = diary.firstOrNull { it.appointment.id == appointmentId }?.appointment
                            if (old != null && !old.takesTime && old.start != start) put("status", AppointmentStatus.BOOKED)
                            // The old reminder gave the old time (the server clears it too).
                            if (old?.remindedAt != null && old.start != start) put("reminded_at", JsonNull)
                        }
                    },
                )
                _state.update { it.copy(saving = false, saved = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(saving = false, error = e.toDataError()) }
            }
        }
    }

    /** Applies a change and works out the matching patients and clashes again. */
    private fun change(block: (BookingState) -> BookingState) = _state.update { old ->
        val s = block(old)
        val start = Dates.instant(s.startsAt)
        val q = PatientSearch.normalize(s.query)
        s.copy(
            matches = if (q.isEmpty() || s.patient != null) emptyList() else people.filter { p ->
                q in PatientSearch.normalize(p.fullName) || p.phone?.normalizeDigits()?.contains(q) == true || p.fileNumber?.normalizeDigits()?.lowercase() == q
            }.take(20),
            clashes = start?.let { Diary.overlapping(diary, it, s.minutes, appointmentId) }.orEmpty(),
            inPast = start != null && start < Dates.now(),
            error = null,
        )
    }
}
