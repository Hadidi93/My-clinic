package com.myclinic.app.ui.appointments

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.data.secretary.SecretaryRepository
import com.myclinic.app.data.toDataError
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.navigation.RemindersRoute
import com.myclinic.app.ui.patients.formatLocalTime
import com.myclinic.app.ui.prescriptions.ChoiceChips
import com.myclinic.app.ui.prescriptions.HelpText
import com.myclinic.app.ui.prescriptions.RxScaffold
import com.myclinic.domain.appointment.Diary
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.appointment.Reminder
import com.myclinic.domain.appointment.ReminderWording
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.RecordTable
import com.myclinic.shared.resources.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

data class RemindersState(
    val loading: Boolean = true,
    /** Only one visit was asked for, not a whole day. */
    val single: Boolean = false,
    val day: LocalDate = Dates.today(),
    val language: String = ReminderWording.ARABIC,
    val items: List<DiaryItem> = emptyList(),
    val doctorName: String = "",
    val clinic: String = "",
    val wording: ReminderWording = ReminderWording(),
    /** Only the doctor may change the wording. */
    val canEdit: Boolean = false,
    /** Not null: the wording is being edited. */
    val draft: String? = null,
    val saving: Boolean = false,
    val error: DataError? = null,
) {
    fun text(item: DiaryItem): String? =
        item.appointment.start?.let { Reminder.text(wording, language, doctorName, clinic, it) }
    val draftUsable: Boolean get() = draft?.let(Reminder::isUsable) ?: true
}

/**
 * Reminders for one day or one visit, for the doctor (from the phone's own
 * copy) or for their secretary (doctorId given: from the server). The app only
 * prepares the message; WhatsApp sends it.
 */
class RemindersViewModel(
    savedStateHandle: SavedStateHandle,
    private val patients: PatientRepository,
    private val doctors: DoctorRepository,
    private val secretary: SecretaryRepository,
) : ViewModel() {
    private val doctorId: String? = savedStateHandle[RemindersRoute::doctorId.name]
    private val appointmentId: String? = savedStateHandle[RemindersRoute::appointmentId.name]
    private val firstDay = Dates.localDate(savedStateHandle[RemindersRoute::day.name]) ?: Dates.today().plus(1, DateTimeUnit.DAY)

    private val _state = MutableStateFlow(RemindersState(single = appointmentId != null, day = firstDay, canEdit = doctorId == null))
    val state: StateFlow<RemindersState> = _state.asStateFlow()
    private var all: List<DiaryItem> = emptyList()
    private var loading: Job? = null

    init {
        if (doctorId == null) {
            viewModelScope.launch {
                combine(patients.records, doctors.myProfile) { records, me -> records to me }.collect { (records, me) ->
                    if (me == null) return@collect
                    all = Diary.all(records, me.id)
                    _state.update {
                        it.copy(loading = false, doctorName = me.fullName, clinic = me.hospital.orEmpty(), wording = me.reminder).withItems()
                    }
                }
            }
        }
    }

    private fun RemindersState.withItems() = copy(
        items = Diary.toRemind(Diary.onDay(all, day), Dates.now()).filter { appointmentId == null || it.appointment.id == appointmentId },
    )

    /** Also drops visits whose time has come since the screen was last looked at. */
    fun refresh() {
        val doctor = doctorId
        if (doctor == null) {
            _state.update { it.withItems() }
            return
        }
        loading?.cancel()
        loading = viewModelScope.launch {
            val day = _state.value.day
            val zone = TimeZone.currentSystemDefault()
            val links = secretary.links()
            val visits = secretary.diary(doctor, day.atStartOfDayIn(zone), day.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone))
            all = visits.getOrDefault(emptyList())
            val link = links.getOrNull()?.firstOrNull { it.doctor.id == doctor }
            val failure = links.exceptionOrNull() ?: visits.exceptionOrNull()
            if (link == null) all = emptyList() // without the doctor's name there is no message
            _state.update {
                it.copy(
                    loading = false, error = failure?.toDataError(),
                    doctorName = link?.doctor?.fullName ?: it.doctorName, clinic = link?.doctor?.hospital ?: it.clinic,
                    wording = link?.reminder ?: it.wording,
                ).withItems()
            }
        }
    }

    fun onDay(value: LocalDate) {
        if (doctorId != null) all = emptyList()
        _state.update { it.copy(day = value, loading = doctorId != null).withItems() }
        refresh()
    }

    fun move(days: Int) = onDay(_state.value.day.plus(days, DateTimeUnit.DAY))
    fun onLanguage(lang: String) = _state.update { if (it.draft != null) it else it.copy(language = lang) }

    /** WhatsApp was opened with the message for [item]. */
    fun onOpened(item: DiaryItem) {
        val now = Dates.nowIso()
        viewModelScope.launch {
            val result = runCatching {
                if (doctorId == null) {
                    patients.saveChanges(RecordTable.APPOINTMENTS, item.patient.id, item.appointment.id, buildJsonObject { put("reminded_at", now) })
                } else {
                    secretary.markReminded(doctorId, item.appointment.id).getOrThrow()
                    all = all.map { if (it.appointment.id == item.appointment.id) it.copy(appointment = it.appointment.copy(remindedAt = now)) else it }
                    _state.update { it.withItems() }
                }
            }
            result.exceptionOrNull()?.let { e -> _state.update { it.copy(error = e.toDataError()) } }
        }
    }

    // ---- The doctor's own wording ----

    fun startEdit() = _state.update { s ->
        s.copy(draft = s.wording.of(s.language).ifBlank { Reminder.standard(s.language, s.doctorName, s.clinic) }, error = null)
    }
    fun onDraft(text: String) = _state.update { it.copy(draft = text) }
    fun cancelEdit() = _state.update { it.copy(draft = null) }

    /** [standard]: go back to the app's own wording. */
    fun saveDraft(standard: Boolean = false) {
        val s = _state.value
        val draft = s.draft ?: return
        if (s.saving || (!standard && !s.draftUsable)) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            doctors.setReminder(s.wording.with(s.language, if (standard) "" else draft.trim()))
                .onSuccess { _state.update { it.copy(saving = false, draft = null) } }
                .onFailure { e -> _state.update { it.copy(saving = false, error = e.toDataError()) } }
        }
    }
}

@Composable
fun RemindersScreen(onBack: () -> Unit, viewModel: RemindersViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val links = LocalUriHandler.current
    var noWhatsApp by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    RxScaffold(stringResource(Res.string.rem_title), onBack) {
        if (!state.single) DayPicker(state.day, viewModel::onDay, viewModel::move)
        ChoiceChips(
            listOf(ReminderWording.ARABIC to "العربية", ReminderWording.ENGLISH to "English"), state.language, viewModel::onLanguage,
        )
        val draft = state.draft
        if (draft != null) {
            OutlinedTextField(
                draft, viewModel::onDraft, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.rem_wording)) }, minLines = 4,
                isError = !state.draftUsable, supportingText = { Text(stringResource(Res.string.rem_wording_help)) },
            )
            HelpText(stringResource(Res.string.rem_private))
            ErrorMessage(state.error?.message())
            PrimaryButton(stringResource(Res.string.save), { viewModel.saveDraft() }, loading = state.saving, enabled = state.draftUsable)
            SecondaryButton(stringResource(Res.string.rem_standard), { viewModel.saveDraft(standard = true) }, enabled = !state.saving)
            TextButton(onClick = viewModel::cancelEdit, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.cancel)) }
            return@RxScaffold
        }
        if (noWhatsApp) MessageCard(stringResource(Res.string.rem_no_whatsapp))
        ErrorMessage(state.error?.message())
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (state.items.isEmpty()) {
            if (state.error == null) HelpText(stringResource(if (state.single) Res.string.rem_not_now else Res.string.rem_none))
        } else {
            MessageCard(stringResource(Res.string.rem_message), state.text(state.items.first()))
            HelpText(stringResource(Res.string.rem_help))
        }
        state.items.forEach { item ->
            ReminderCard(item) { number ->
                val text = state.text(item) ?: return@ReminderCard
                // Fails if WhatsApp isn't installed.
                val opened = runCatching { links.openUri(Reminder.whatsAppLink(number, text)) }.isSuccess
                noWhatsApp = !opened
                if (opened) viewModel.onOpened(item)
            }
        }
        if (state.canEdit) {
            TextButton(onClick = viewModel::startEdit, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.rem_edit)) }
        }
    }
}

@Composable
private fun ReminderCard(item: DiaryItem, onOpen: (number: String) -> Unit) {
    val number = Reminder.whatsAppNumber(item.patient.phone)
    val done = item.appointment.remindedAt != null
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item.appointment.start?.let {
                Text(formatLocalTime(it), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(item.patient.fullName, style = MaterialTheme.typography.titleMedium)
            item.patient.phone?.takeIf { it.isNotBlank() }?.let { HelpText(it) }
            if (done) Text(stringResource(Res.string.rem_done), color = MaterialTheme.colorScheme.primary)
            when {
                number == null -> Text(stringResource(Res.string.rem_no_number), color = MaterialTheme.colorScheme.error)
                done -> SecondaryButton(stringResource(Res.string.rem_again), { onOpen(number) })
                else -> PrimaryButton(stringResource(Res.string.rem_open), { onOpen(number) })
            }
        }
    }
}
