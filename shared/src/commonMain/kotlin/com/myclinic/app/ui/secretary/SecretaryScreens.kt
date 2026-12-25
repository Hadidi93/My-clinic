package com.myclinic.app.ui.secretary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.appointments.BookingForm
import com.myclinic.app.ui.appointments.DayPicker
import com.myclinic.app.ui.appointments.PayButton
import com.myclinic.app.ui.appointments.RemindButton
import com.myclinic.app.ui.appointments.VisitCard
import com.myclinic.app.ui.components.AppTextField
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.PlatformBackHandler
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.RequestNotificationPermission
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.SecureScreen
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.consults.DoctorPicker
import com.myclinic.app.ui.consults.DoctorRow
import com.myclinic.app.ui.patients.optionLabel
import com.myclinic.app.ui.patients.sexAgeLine
import com.myclinic.app.ui.prescriptions.AskDialog
import com.myclinic.app.ui.prescriptions.ChoiceChips
import com.myclinic.app.ui.prescriptions.HelpText
import com.myclinic.app.ui.prescriptions.RxScaffold
import com.myclinic.app.ui.prescriptions.SectionTitle
import com.myclinic.app.ui.prescriptions.SwitchRow
import com.myclinic.domain.model.Doctor
import com.myclinic.domain.record.Patient
import com.myclinic.shared.resources.*
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** The doctor's side: who asks to work with me, who does, and removing them. */
@Composable
fun SecretariesScreen(onBack: () -> Unit, viewModel: SecretariesViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    RxScaffold(stringResource(Res.string.sec_mine), onBack) {
        HelpText(stringResource(Res.string.sec_mine_help))
        ErrorMessage(state.error?.message())
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        SwitchRow(stringResource(Res.string.sec_alerts), state.bookingAlerts, viewModel::setBookingAlerts, enabled = !state.busy,
            help = stringResource(Res.string.sec_alerts_help))
        if (state.links.isEmpty() && state.error == null) Text(stringResource(Res.string.sec_mine_none))
        state.links.sortedBy { it.accepted }.forEach { link ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(if (link.accepted) Res.string.sec_works else Res.string.sec_wants),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(link.secretaryName, style = MaterialTheme.typography.titleMedium)
                    listOfNotNull(link.secretaryPhone, link.secretaryEmail).filter { it.isNotBlank() }.forEach { Text(it) }
                    if (link.accepted) {
                        TextButton(onClick = { removing = link.id }, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(Res.string.sec_remove), color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        HelpText(stringResource(Res.string.sec_wants_help))
                        PrimaryButton(stringResource(Res.string.sec_accept), { viewModel.respond(link, true) }, enabled = !state.busy)
                        SecondaryButton(stringResource(Res.string.sec_refuse), { viewModel.respond(link, false) }, enabled = !state.busy)
                    }
                }
            }
        }
    }
    state.links.firstOrNull { it.id == removing }?.let { link ->
        AskDialog(
            stringResource(Res.string.sec_remove_title), stringResource(Res.string.sec_remove_body),
            yes = stringResource(Res.string.sec_remove), no = stringResource(Res.string.cancel),
            onYes = { removing = null; viewModel.end(link) }, onNo = { removing = null },
        )
    }
}

/** The secretary's first screen: the doctors they work for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretaryHomeScreen(
    secretary: Doctor,
    onOpenProfile: () -> Unit,
    onAskDoctor: () -> Unit,
    onOpenDiary: (doctorId: String) -> Unit,
    viewModel: SecretariesViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var leaving by rememberSaveable { mutableStateOf<String?>(null) }
    RequestNotificationPermission()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    SecureScreen {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(stringResource(Res.string.sec_my_doctors)) }, actions = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(Res.string.refresh))
                    }
                    IconButton(onClick = onOpenProfile) {
                        Icon(Icons.Filled.AccountCircle, contentDescription = stringResource(Res.string.open_profile))
                    }
                })
            },
            bottomBar = {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    SecondaryButton(stringResource(Res.string.sec_ask_doctor), onAskDoctor)
                }
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(Res.string.home_greeting, secretary.fullName), style = MaterialTheme.typography.headlineSmall)
                ErrorMessage(state.error?.message())
                if (state.loading) {
                    FullScreenLoading()
                    return@Column
                }
                if (state.links.isEmpty() && state.error == null) Text(stringResource(Res.string.sec_no_doctors))
                state.links.sortedByDescending { it.accepted }.forEach { link ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val open = link.accepted && link.doctorActive
                        DoctorRow(link.doctor, selected = open, onClick = if (open) ({ onOpenDiary(link.doctor.id) }) else null)
                        when {
                            open -> PrimaryButton(stringResource(Res.string.sec_open_diary), { onOpenDiary(link.doctor.id) })
                            link.accepted -> HelpText(stringResource(Res.string.sec_doctor_inactive))
                            else -> HelpText(stringResource(Res.string.sec_waiting))
                        }
                        TextButton(
                            onClick = { if (link.accepted) leaving = link.id else viewModel.end(link) },
                            enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(if (link.accepted) Res.string.sec_leave else Res.string.sec_cancel_request)) }
                    }
                }
            }
        }
    }
    state.links.firstOrNull { it.id == leaving }?.let { link ->
        AskDialog(
            stringResource(Res.string.sec_leave_title), stringResource(Res.string.sec_leave_body),
            yes = stringResource(Res.string.sec_leave), no = stringResource(Res.string.cancel),
            onYes = { leaving = null; viewModel.end(link) }, onNo = { leaving = null },
        )
    }
}

/** A secretary searches for a doctor and sends a request. */
@Composable
fun AskDoctorScreen(onClose: () -> Unit, viewModel: AskDoctorViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.sent) { if (state.sent) onClose() }
    RxScaffold(stringResource(Res.string.sec_ask_doctor), onClose) {
        HelpText(stringResource(Res.string.sec_ask_help))
        DoctorPicker(state.query, viewModel::onQuery, state.results, state.searching, state.selected, viewModel::onSelect)
        ErrorMessage(state.error?.message())
        PrimaryButton(stringResource(Res.string.sec_send_request), viewModel::send, loading = state.sending, enabled = state.selected != null)
    }
}

/** One doctor's appointments, for their secretary. */
@Composable
fun SecretaryDiaryScreen(
    onBack: () -> Unit,
    onBook: (day: LocalDate) -> Unit,
    onChange: (day: LocalDate, appointmentId: String) -> Unit,
    onRemind: (day: LocalDate?, appointmentId: String?) -> Unit,
    onPay: (com.myclinic.domain.appointment.Appointment) -> Unit,
    onPayments: () -> Unit,
    viewModel: SecretaryDiaryViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    RxScaffold(
        state.doctorName.ifEmpty { stringResource(Res.string.ap_title) }, onBack,
        bottomBar = {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                PrimaryButton(stringResource(Res.string.ap_book), { onBook(state.day) })
            }
        },
    ) {
        DayPicker(state.day, viewModel::onDay, viewModel::move)
        SecondaryButton(stringResource(Res.string.rem_tomorrow), { onRemind(null, null) })
        SecondaryButton(stringResource(Res.string.fee_today_title), onPayments)
        ErrorMessage(state.error?.message())
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (state.items.isEmpty() && state.error == null) HelpText(stringResource(Res.string.ap_none))
        state.items.forEach { item ->
            VisitCard(
                item, open = open == item.appointment.id,
                onToggle = { open = if (open == item.appointment.id) null else item.appointment.id },
                onStatus = { viewModel.setStatus(item, it) },
                onChange = { onChange(state.day, item.appointment.id) },
                details = {
                    val p = item.patient
                    listOf(sexAgeLine(p.sex, p.ageYears, p.fileNumber), p.phone.orEmpty()).filter { it.isNotEmpty() }.forEach { Text(it) }
                },
            ) {
                RemindButton(item) { onRemind(state.day, item.appointment.id) }
                PayButton(item) { onPay(item.appointment) }
                if (viewModel.canCorrect(item.patient)) {
                    TextButton(onClick = { viewModel.startCorrection(item.patient) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(Res.string.sec_correct))
                    }
                }
            }
        }
    }
    state.correction?.let { c ->
        AlertDialog(
            onDismissRequest = viewModel::cancelCorrection,
            title = { Text(stringResource(Res.string.sec_correct)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppTextField(c.name, viewModel::onName, stringResource(Res.string.sec_name), capitalization = KeyboardCapitalization.Words,
                        error = if (c.showErrors && c.nameMissing) stringResource(Res.string.sec_name_missing) else null)
                    AppTextField(c.phone, viewModel::onPhone, stringResource(Res.string.phone), keyboardType = KeyboardType.Phone,
                        error = if (c.showErrors && c.phoneWrong) stringResource(Res.string.sec_phone_wrong) else null)
                    ErrorMessage(c.error?.message())
                }
            },
            confirmButton = { TextButton(onClick = viewModel::saveCorrection, enabled = !c.saving) { Text(stringResource(Res.string.save)) } },
            dismissButton = { TextButton(onClick = viewModel::cancelCorrection) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}

/** Booking for the doctor, with a form for a patient who isn't in the list yet. */
@Composable
fun SecretaryBookScreen(onClose: () -> Unit, viewModel: SecretaryBookViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val form = state.newPatient
    if (form == null) {
        BookingForm(state.booking, viewModel, onClose, onAddPatient = viewModel::openNewPatient)
    } else {
        PlatformBackHandler(enabled = true, onBack = viewModel::closeNewPatient)
        NewPatientScreen(form, viewModel)
    }
}

@Composable
private fun NewPatientScreen(form: NewPatientForm, viewModel: SecretaryBookViewModel) {
    RxScaffold(stringResource(Res.string.sec_add_title), viewModel::closeNewPatient) {
        AppTextField(form.name, { v -> viewModel.onNewPatient { it.copy(name = v) } }, stringResource(Res.string.sec_name),
            capitalization = KeyboardCapitalization.Words,
            error = if (form.showErrors && form.nameMissing) stringResource(Res.string.sec_name_missing) else null)
        ChoiceChips(listOf("male", "female").map { it to optionLabel(it).orEmpty() }, form.sex) { v -> viewModel.onNewPatient { it.copy(sex = v) } }
        AppTextField(form.age, { v -> viewModel.onNewPatient { it.copy(age = v) } }, stringResource(Res.string.sec_age),
            keyboardType = KeyboardType.Number,
            error = if (form.showErrors && form.ageWrong) stringResource(Res.string.sec_age_wrong) else null)
        AppTextField(form.phone, { v -> viewModel.onNewPatient { it.copy(phone = v) } }, stringResource(Res.string.phone),
            keyboardType = KeyboardType.Phone,
            error = if (form.showErrors && form.phoneWrong) stringResource(Res.string.sec_phone_wrong) else null)
        AppTextField(form.fileNumber, { v -> viewModel.onNewPatient { it.copy(fileNumber = v) } }, stringResource(Res.string.sec_file_number))
        ErrorMessage(form.error?.message())
        if (form.similar.isEmpty()) {
            PrimaryButton(stringResource(Res.string.sec_add_save), { viewModel.addPatient() }, loading = form.saving)
        } else {
            SectionTitle(stringResource(Res.string.sec_similar))
            HelpText(stringResource(Res.string.sec_similar_help))
            form.similar.forEach { SimilarPatient(it) { viewModel.useExisting(it) } }
            SecondaryButton(stringResource(Res.string.sec_add_anyway), { viewModel.addPatient(confirmed = true) }, enabled = !form.saving)
        }
    }
}

@Composable
private fun SimilarPatient(patient: Patient, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp)) {
            Text(patient.fullName, style = MaterialTheme.typography.titleSmall)
            listOf(sexAgeLine(patient.sex, patient.ageYears, patient.fileNumber), patient.phone.orEmpty())
                .filter { it.isNotEmpty() }.forEach { HelpText(it) }
        }
    }
}
