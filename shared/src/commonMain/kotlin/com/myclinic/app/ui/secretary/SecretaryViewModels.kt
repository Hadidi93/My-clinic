package com.myclinic.app.ui.secretary

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.notifications.NotificationRepository
import com.myclinic.app.data.secretary.NewSecretaryPatient
import com.myclinic.app.data.secretary.SecretaryRepository
import com.myclinic.app.data.secretary.VisitTime
import com.myclinic.app.data.toDataError
import com.myclinic.app.ui.appointments.BookingActions
import com.myclinic.app.ui.appointments.BookingState
import com.myclinic.app.ui.navigation.SecretaryBookRoute
import com.myclinic.app.ui.navigation.SecretaryDiaryRoute
import com.myclinic.domain.appointment.AppointmentStatus
import com.myclinic.domain.appointment.Diary
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.consult.DoctorCard
import com.myclinic.domain.consult.NotificationKind
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.Patient
import com.myclinic.domain.secretary.SecretaryLink
import com.myclinic.domain.validation.ProfileField
import com.myclinic.domain.validation.ProfileInput
import com.myclinic.domain.validation.ProfileValidator
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val SEARCH_DELAY_MS = 350L

/** The doctor's visits from [first] to [last], both included, in this phone's time. */
private suspend fun SecretaryRepository.days(doctorId: String, first: LocalDate, last: LocalDate): Result<List<DiaryItem>> {
    val zone = TimeZone.currentSystemDefault()
    return diary(doctorId, first.atStartOfDayIn(zone), last.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone))
}

/** Phone numbers may be left empty; a typed one must look like one. */
private fun validPhone(phone: String): Boolean = phone.isBlank() ||
    ProfileField.PHONE !in ProfileValidator.validate(ProfileInput("", "", "", "", phone))

data class SecretariesState(
    val loading: Boolean = true,
    val links: List<SecretaryLink> = emptyList(),
    val busy: Boolean = false,
    /** Doctors: a notification when a secretary books, moves or cancels. */
    val bookingAlerts: Boolean = true,
    val error: DataError? = null,
)

/** Who works with whom: the doctor's "My secretaries" and the secretary's first screen. */
class SecretariesViewModel(
    private val repository: SecretaryRepository,
    private val notifications: NotificationRepository,
    private val doctors: DoctorRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(SecretariesState())
    val state: StateFlow<SecretariesState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            doctors.myProfile.collect { me -> if (me != null) _state.update { it.copy(bookingAlerts = me.bookingAlerts) } }
        }
        viewModelScope.launch {
            notifications.pushReceived.collect { if (it in KINDS) refresh() }
        }
    }

    fun refresh() {
        _state.update { it.copy(error = null) }
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        repository.links()
            .onSuccess { links ->
                _state.update { it.copy(loading = false, links = links) }
                notifications.refresh()
                // This screen shows them all.
                notifications.markRead(notifications.notifications.value.filter { it.kind in KINDS }.map { it.id })
            }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.toDataError()) } }
    }

    fun respond(link: SecretaryLink, accept: Boolean) = act { repository.respond(link.id, accept) }
    fun setBookingAlerts(on: Boolean) = act { doctors.setBookingAlerts(on).map { } }
    fun end(link: SecretaryLink) = act { repository.end(link.id) }

    private fun act(action: suspend () -> Result<Unit>) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val failure = action().exceptionOrNull()
            load() // also after a refusal: the other side may have changed it
            _state.update { it.copy(busy = false, error = failure?.toDataError() ?: it.error) }
        }
    }

    private companion object {
        val KINDS = setOf(NotificationKind.SECRETARY_REQUEST, NotificationKind.SECRETARY_RESPONSE)
    }
}

data class AskDoctorState(
    val query: String = "",
    val results: List<DoctorCard> = emptyList(),
    val searching: Boolean = false,
    val selected: DoctorCard? = null,
    val sending: Boolean = false,
    val sent: Boolean = false,
    val error: DataError? = null,
)

/** A secretary looks for a doctor and asks to work for them. */
class AskDoctorViewModel(private val repository: SecretaryRepository) : ViewModel() {
    private val _state = MutableStateFlow(AskDoctorState())
    val state: StateFlow<AskDoctorState> = _state.asStateFlow()
    private var search: Job? = null

    fun onQuery(text: String) {
        _state.update { it.copy(query = text, selected = null, error = null, searching = text.trim().length >= 3, results = emptyList()) }
        search?.cancel()
        if (text.trim().length < 3) return
        search = viewModelScope.launch {
            delay(SEARCH_DELAY_MS)
            repository.findDoctors(text)
                .onSuccess { found -> _state.update { it.copy(searching = false, results = found) } }
                .onFailure { e -> _state.update { it.copy(searching = false, error = e.toDataError()) } }
        }
    }

    fun onSelect(doctor: DoctorCard) = _state.update { it.copy(selected = doctor, error = null) }

    fun send() {
        val s = _state.value
        val doctor = s.selected ?: return
        if (s.sending || s.sent) return
        _state.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            repository.requestDoctor(doctor.id)
                .onSuccess { _state.update { it.copy(sending = false, sent = true) } }
                .onFailure { e -> _state.update { it.copy(sending = false, error = e.toDataError()) } }
        }
    }
}

/** A patient's name and phone being corrected. */
data class PatientCorrection(
    val patientId: String,
    val name: String,
    val phone: String,
    val showErrors: Boolean = false,
    val saving: Boolean = false,
    val error: DataError? = null,
) {
    val nameMissing: Boolean get() = name.isBlank()
    val phoneWrong: Boolean get() = !validPhone(phone)
}

data class SecretaryDiaryState(
    val loading: Boolean = true,
    val doctorName: String = "",
    val day: LocalDate = Dates.today(),
    val items: List<DiaryItem> = emptyList(),
    val correction: PatientCorrection? = null,
    val error: DataError? = null,
)

/** One doctor's appointments, one day at a time, read from the server each time. */
class SecretaryDiaryViewModel(
    savedStateHandle: SavedStateHandle,
    private val repository: SecretaryRepository,
) : ViewModel() {
    val doctorId: String = checkNotNull(savedStateHandle[SecretaryDiaryRoute::doctorId.name])
    private val _state = MutableStateFlow(SecretaryDiaryState())
    val state: StateFlow<SecretaryDiaryState> = _state.asStateFlow()
    private var loading: Job? = null

    init {
        viewModelScope.launch {
            repository.links().onSuccess { links ->
                val name = links.firstOrNull { it.doctor.id == doctorId }?.doctor?.fullName.orEmpty()
                _state.update { it.copy(doctorName = name) }
            }
        }
    }

    fun refresh() {
        loading?.cancel() // only the day shown last counts
        loading = viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val day = _state.value.day
        repository.days(doctorId, day, day)
            .onSuccess { items -> _state.update { it.copy(loading = false, items = items, error = null) } }
            // Nothing stays on screen if access has just ended.
            .onFailure { e -> _state.update { it.copy(loading = false, items = emptyList(), error = e.toDataError()) } }
    }

    fun onDay(value: LocalDate) {
        _state.update { it.copy(day = value, items = emptyList(), loading = true) }
        refresh()
    }

    fun move(days: Int) = onDay(_state.value.day.plus(days, DateTimeUnit.DAY))

    fun setStatus(item: DiaryItem, status: String) {
        if (item.appointment.status == status) return
        viewModelScope.launch {
            val failure = repository.change(doctorId, item.appointment.id, status = status).exceptionOrNull()
            load()
            if (failure != null) _state.update { it.copy(error = failure.toDataError()) }
        }
    }

    fun canCorrect(patient: Patient): Boolean = patient.ownerId == doctorId
    fun startCorrection(patient: Patient) =
        _state.update { it.copy(correction = PatientCorrection(patient.id, patient.fullName, patient.phone.orEmpty())) }
    fun cancelCorrection() = _state.update { it.copy(correction = null) }
    fun onName(value: String) = correct { it.copy(name = value, error = null) }
    fun onPhone(value: String) = correct { it.copy(phone = value, error = null) }

    private fun correct(change: (PatientCorrection) -> PatientCorrection) = _state.update { it.copy(correction = it.correction?.let(change)) }

    fun saveCorrection() {
        val c = _state.value.correction ?: return
        if (c.saving) return
        if (c.nameMissing || c.phoneWrong) {
            correct { it.copy(showErrors = true) }
            return
        }
        correct { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            repository.correctPatient(doctorId, c.patientId, c.name.trim(), ProfileValidator.cleanPhone(c.phone))
                .onSuccess {
                    cancelCorrection()
                    load()
                }
                .onFailure { e -> correct { it.copy(saving = false, error = e.toDataError()) } }
        }
    }
}

/** A patient being added while booking. */
data class NewPatientForm(
    val name: String = "",
    val sex: String = "unknown",
    val age: String = "",
    val phone: String = "",
    val fileNumber: String = "",
    val showErrors: Boolean = false,
    /** Patients of this doctor with the same name or phone, shown before adding another. */
    val similar: List<Patient> = emptyList(),
    val saving: Boolean = false,
    val error: DataError? = null,
) {
    val ageYears: Int? get() = age.normalizeDigits().trim().toIntOrNull()
    val nameMissing: Boolean get() = name.isBlank()
    val ageWrong: Boolean get() = age.isNotBlank() && ageYears !in 0..130
    val phoneWrong: Boolean get() = !validPhone(phone)
}

data class SecretaryBookState(
    val booking: BookingState = BookingState(),
    /** Not null: the "new patient" form is open. */
    val newPatient: NewPatientForm? = null,
)

/** Books a visit for a doctor, or moves one; can add the patient on the way. */
@OptIn(ExperimentalUuidApi::class)
class SecretaryBookViewModel(
    savedStateHandle: SavedStateHandle,
    private val repository: SecretaryRepository,
) : ViewModel(), BookingActions {
    private val doctorId: String = checkNotNull(savedStateHandle[SecretaryBookRoute::doctorId.name])
    private val appointmentId: String? = savedStateHandle[SecretaryBookRoute::appointmentId.name]
    private val firstDay: LocalDate = Dates.localDate(savedStateHandle[SecretaryBookRoute::day.name]) ?: Dates.today()

    // Chosen once, so pressing Save again after a lost connection can't book or add twice.
    private val newAppointmentId = Uuid.random().toString()
    private var newPatientId = Uuid.random().toString()

    private val _state = MutableStateFlow(SecretaryBookState(BookingState(editing = appointmentId != null)))
    val state: StateFlow<SecretaryBookState> = _state.asStateFlow()
    private var around: List<DiaryItem> = emptyList()
    private var original: DiaryItem? = null
    private var search: Job? = null
    private var diaryLoad: Job? = null

    init { load() }

    fun load() {
        booking { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val links = repository.links()
            val visits = loadAround(firstDay)
            val failure = links.exceptionOrNull() ?: visits.exceptionOrNull()
            if (failure != null) {
                booking { it.copy(loading = false, error = failure.toDataError()) }
                return@launch
            }
            if (appointmentId == null) {
                val usual = links.getOrThrow().firstOrNull { it.doctor.id == doctorId }?.appointmentMinutes ?: 20
                booking { it.copy(loading = false, minutes = usual, startsAt = Diary.suggestedStart(around, firstDay, Dates.now()).toString()) }
            } else {
                val item = around.firstOrNull { it.appointment.id == appointmentId }
                original = item
                booking {
                    if (item == null) it.copy(loading = false, notFound = true)
                    else it.copy(loading = false, patient = item.patient, startsAt = item.appointment.startsAt,
                        minutes = item.appointment.durationMinutes, visitType = item.appointment.visitType)
                }
            }
        }
    }

    /** The day before to the day after, so visits running past midnight count too. */
    private suspend fun loadAround(day: LocalDate): Result<List<DiaryItem>> =
        repository.days(doctorId, day.minus(1, DateTimeUnit.DAY), day.plus(1, DateTimeUnit.DAY)).onSuccess { around = it }

    /** Changes the form and works out the clashes again. */
    private fun booking(change: (BookingState) -> BookingState) = _state.update { s ->
        val b = change(s.booking)
        val start = Dates.instant(b.startsAt)
        s.copy(booking = b.copy(
            clashes = start?.let { Diary.overlapping(around, it, b.minutes, appointmentId ?: newAppointmentId) }.orEmpty(),
            inPast = start != null && start < Dates.now(),
        ))
    }

    override fun onQuery(text: String) {
        booking { it.copy(query = text, error = null, matches = emptyList()) }
        search?.cancel()
        if (text.trim().length < 2) return
        search = viewModelScope.launch {
            delay(SEARCH_DELAY_MS)
            repository.findPatients(doctorId, text)
                .onSuccess { found -> booking { it.copy(matches = found) } }
                .onFailure { e -> booking { it.copy(error = e.toDataError()) } }
        }
    }

    override fun onPatient(patient: Patient?) {
        search?.cancel()
        booking { if (it.editing) it else it.copy(patient = patient, query = "", matches = emptyList(), error = null) }
    }

    override fun onStart(iso: String) {
        booking { it.copy(startsAt = iso, error = null) }
        val day = Dates.instant(iso)?.toLocalDateTime(TimeZone.currentSystemDefault())?.date ?: return
        diaryLoad?.cancel()
        diaryLoad = viewModelScope.launch {
            loadAround(day)
            booking { it }
        }
    }

    override fun onMinutes(minutes: Int) = booking { it.copy(minutes = minutes.coerceIn(Diary.MIN_LENGTH, Diary.MAX_LENGTH), error = null) }
    override fun onVisitType(type: String) = booking { it.copy(visitType = type, error = null) }
    override fun dismissClash() = booking { it.copy(askClash = false) }

    override fun save(confirmed: Boolean) {
        val b = _state.value.booking
        val patient = b.patient
        val start = Dates.instant(b.startsAt)
        if (b.saving || b.saved) return
        if (patient == null || start == null) {
            booking { it.copy(showErrors = true) }
            return
        }
        booking { it.copy(saving = true, askClash = false, error = null) }
        diaryLoad?.cancel()
        viewModelScope.launch {
            // The doctor or another secretary may have booked something meanwhile.
            loadAround(start.toLocalDateTime(TimeZone.currentSystemDefault()).date)
                .onFailure { e ->
                    booking { it.copy(saving = false, error = e.toDataError()) }
                    return@launch
                }
            booking { it }
            if (_state.value.booking.clashes.isNotEmpty() && !confirmed) {
                booking { it.copy(saving = false, askClash = true) }
                return@launch
            }
            store(patient, start, b)
                .onSuccess { booking { it.copy(saving = false, saved = true) } }
                .onFailure { e -> booking { it.copy(saving = false, error = e.toDataError()) } }
        }
    }

    private suspend fun store(patient: Patient, start: Instant, b: BookingState): Result<Unit> {
        val time = VisitTime(start, b.minutes, b.visitType)
        if (appointmentId == null) return repository.book(doctorId, newAppointmentId, patient.id, time)
        // A cancelled or missed visit given a new time is booked again.
        val old = original?.appointment
        val again = old != null && !old.takesTime && old.start != start
        return repository.change(doctorId, appointmentId, time, if (again) AppointmentStatus.BOOKED else null)
    }

    // ---- Adding the patient ----

    fun openNewPatient() {
        newPatientId = Uuid.random().toString()
        // What was typed in the search is most likely the name or the phone.
        val typed = _state.value.booking.query.trim()
        val isPhone = typed.isNotEmpty() && typed.normalizeDigits().all { it.isDigit() || it in "+ -" }
        _state.update { it.copy(newPatient = NewPatientForm(name = if (isPhone) "" else typed, phone = if (isPhone) typed else "")) }
    }

    fun closeNewPatient() = _state.update { it.copy(newPatient = null) }
    fun onNewPatient(change: (NewPatientForm) -> NewPatientForm) =
        _state.update { s -> s.copy(newPatient = s.newPatient?.let { change(it).copy(similar = emptyList(), error = null) }) }

    private fun form(change: (NewPatientForm) -> NewPatientForm) = _state.update { s -> s.copy(newPatient = s.newPatient?.let(change)) }

    /** Someone with this name or phone already exists: use them. */
    fun useExisting(patient: Patient) {
        closeNewPatient()
        onPatient(patient)
    }

    /** Adds the patient; if a similar one exists only after [confirmed]. */
    fun addPatient(confirmed: Boolean = false) {
        val f = _state.value.newPatient ?: return
        if (f.saving) return
        if (f.nameMissing || f.ageWrong || f.phoneWrong) {
            form { it.copy(showErrors = true) }
            return
        }
        form { it.copy(saving = true, error = null) }
        val phone = ProfileValidator.cleanPhone(f.phone)
        viewModelScope.launch {
            if (!confirmed) {
                val found = mutableListOf<Patient>()
                for (q in listOf(f.name.trim(), phone).filter { it.length >= 2 }) {
                    repository.findPatients(doctorId, q)
                        .onSuccess { found += it }
                        .onFailure { e ->
                            form { it.copy(saving = false, error = e.toDataError()) }
                            return@launch
                        }
                }
                // Not the one added a moment ago by a first try whose answer got lost.
                val similar = found.distinctBy { it.id }.filterNot { it.id == newPatientId }
                if (similar.isNotEmpty()) {
                    form { it.copy(saving = false, similar = similar) }
                    return@launch
                }
            }
            repository.addPatient(doctorId, NewSecretaryPatient(newPatientId, f.name.trim(), f.sex, f.ageYears, phone, f.fileNumber.normalizeDigits().trim()))
                .onSuccess { useExisting(it) }
                .onFailure { e -> form { it.copy(saving = false, error = e.toDataError()) } }
        }
    }
}
