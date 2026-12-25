package com.myclinic.app.ui.appointments

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.components.AppTextField
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.currentAppLanguage
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.patients.DateField
import com.myclinic.app.ui.patients.formatLocalTime
import com.myclinic.app.ui.prescriptions.AskDialog
import com.myclinic.app.ui.prescriptions.ChoiceChips
import com.myclinic.app.ui.prescriptions.HelpText
import com.myclinic.app.ui.prescriptions.RxScaffold
import com.myclinic.app.ui.prescriptions.SectionTitle
import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.appointment.AppointmentStatus
import com.myclinic.domain.appointment.Diary
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.appointment.VisitType
import com.myclinic.domain.forms.Localized
import com.myclinic.domain.record.Dates
import com.myclinic.shared.resources.*
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@Composable
private fun chips(labels: Map<String, Localized>): List<Pair<String, String>> {
    val lang = currentAppLanguage()
    return labels.map { (code, text) -> code to text.get(lang) }
}

/** "9:00 – 9:20" */
private fun Appointment.hours(): String = listOfNotNull(start, end).joinToString(" – ") { formatLocalTime(it) }

/** My appointments for one day. */
@Composable
fun DiaryScreen(
    onBack: () -> Unit,
    onBook: (day: LocalDate) -> Unit,
    onChange: (Appointment) -> Unit,
    onOpenPatient: (String) -> Unit,
    onRemind: (day: LocalDate?, appointmentId: String?) -> Unit,
    onPay: (Appointment) -> Unit,
    viewModel: DiaryViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    RxScaffold(
        stringResource(Res.string.ap_title), onBack,
        bottomBar = {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                PrimaryButton(stringResource(Res.string.ap_book), { onBook(state.day) })
            }
        },
    ) {
        DayPicker(state.day, viewModel::onDay, viewModel::move)
        SecondaryButton(stringResource(Res.string.rem_tomorrow), { onRemind(null, null) })
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        ErrorMessage(state.error?.message())
        if (state.items.isEmpty()) HelpText(stringResource(Res.string.ap_none))
        state.items.forEach { item ->
            VisitCard(
                item, open = open == item.appointment.id,
                onToggle = { open = if (open == item.appointment.id) null else item.appointment.id },
                onStatus = { viewModel.setStatus(item, it) },
                onChange = { onChange(item.appointment) },
            ) {
                RemindButton(item) { onRemind(state.day, item.appointment.id) }
                PayButton(item) { onPay(item.appointment) }
                TextButton(onClick = { onOpenPatient(item.patient.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.ap_open_patient))
                }
            }
        }
        TextButton(onClick = { settings = !settings }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(Res.string.ap_usual_length, state.usualMinutes))
        }
        if (settings) {
            ChoiceChips(
                Diary.LENGTHS.map { it.toString() to stringResource(Res.string.ap_minutes, it) }, state.usualMinutes.toString(),
            ) { viewModel.setUsualLength(it.toInt()) }
        }
    }
}

/** Only for visits that can still be reminded. */
@Composable
internal fun RemindButton(item: DiaryItem, onClick: () -> Unit) {
    if (Diary.toRemind(listOf(item), Dates.now()).isEmpty()) return
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.rem_send)) }
}

/** Not for cancelled or missed visits. */
@Composable
internal fun PayButton(item: DiaryItem, onClick: () -> Unit) {
    if (!item.appointment.takesTime) return
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.fee_record)) }
}

/** The day being shown, with arrows to the days around it. */
@Composable
internal fun DayPicker(day: LocalDate, onDay: (LocalDate) -> Unit, onMove: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onMove(-1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(Res.string.ap_previous_day))
        }
        Box(Modifier.weight(1f)) {
            DateField(
                stringResource(if (day == Dates.today()) Res.string.ap_today else Res.string.ap_day),
                day.toString(), error = null, withTime = false,
            ) { v -> onDay(Dates.localDate(v) ?: Dates.today()) } // clearing the date goes back to today
        }
        IconButton(onClick = { onMove(1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(Res.string.ap_next_day))
        }
    }
}

/** An opened visit also shows [details] and what else can be done with it ([extra]). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VisitCard(
    item: DiaryItem, open: Boolean, onToggle: () -> Unit, onStatus: (String) -> Unit, onChange: () -> Unit,
    details: @Composable () -> Unit = {}, extra: @Composable () -> Unit,
) {
    val lang = currentAppLanguage()
    val a = item.appointment
    val color = if (a.takesTime) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = color)) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(a.hours(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(item.patient.fullName, style = MaterialTheme.typography.titleMedium)
            Text(
                listOfNotNull(VisitType.LABELS[a.visitType]?.get(lang), AppointmentStatus.LABELS[a.status]?.get(lang)).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = if (a.takesTime) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
            if (a.remindedAt != null) HelpText(stringResource(Res.string.rem_done))
            if (open) {
                details()
                ChoiceChips(chips(AppointmentStatus.LABELS), a.status, onStatus)
                FlowRow {
                    TextButton(onClick = onChange, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.ap_change)) }
                    extra()
                }
            }
        }
    }
}

/** Booking a visit, or moving one, as the doctor. */
@Composable
fun BookAppointmentScreen(onClose: () -> Unit, onAddPatient: () -> Unit, viewModel: BookAppointmentViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BookingForm(state, viewModel, onClose, onAddPatient)
}

/** The booking form. [onAddPatient]: the patient isn't in the list yet. */
@Composable
internal fun BookingForm(state: BookingState, actions: BookingActions, onClose: () -> Unit, onAddPatient: () -> Unit) {
    LaunchedEffect(state.saved) { if (state.saved) onClose() }
    RxScaffold(stringResource(if (state.editing) Res.string.ap_change_title else Res.string.ap_book), onClose) {
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (state.notFound) {
            ErrorMessage(stringResource(Res.string.ap_not_mine))
            return@RxScaffold
        }
        val patient = state.patient
        if (patient != null) {
            Text(patient.fullName, style = MaterialTheme.typography.titleLarge)
            if (!state.editing) {
                TextButton(onClick = { actions.onPatient(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.ap_other_patient))
                }
            }
        } else {
            AppTextField(
                state.query, actions::onQuery, stringResource(Res.string.ap_find_patient),
                error = if (state.showErrors) stringResource(Res.string.ap_patient_missing) else null,
            )
            state.matches.forEach { p ->
                Card(Modifier.fillMaxWidth().clickable { actions.onPatient(p) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(p.fullName, style = MaterialTheme.typography.titleSmall)
                        listOfNotNull(p.fileNumber, p.phone).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { HelpText(it) }
                    }
                }
            }
            SecondaryButton(stringResource(Res.string.add_patient), onAddPatient)
        }

        DateField(
            stringResource(Res.string.ap_when), state.startsAt, withTime = true, onChange = actions::onStart,
            error = if (state.showErrors && state.startsAt.isEmpty()) stringResource(Res.string.ap_time_missing) else null,
        )
        if (state.inPast) HelpText(stringResource(Res.string.ap_past))
        SectionTitle(stringResource(Res.string.ap_length))
        ChoiceChips(
            (Diary.LENGTHS + state.minutes).distinct().sorted().map { it.toString() to stringResource(Res.string.ap_minutes, it) },
            state.minutes.toString(),
        ) { actions.onMinutes(it.toInt()) }
        SectionTitle(stringResource(Res.string.ap_type))
        ChoiceChips(chips(VisitType.LABELS), state.visitType, actions::onVisitType)

        if (state.clashes.isNotEmpty()) {
            MessageCard(
                stringResource(Res.string.ap_clash),
                state.clashes.joinToString("\n") { "${it.appointment.hours()}  ${it.patient.fullName}" },
            )
        }
        ErrorMessage(state.error?.message())
        PrimaryButton(stringResource(Res.string.save), { actions.save() }, loading = state.saving)
    }
    if (state.askClash) {
        AskDialog(
            stringResource(Res.string.ap_clash), stringResource(Res.string.ap_clash_body),
            yes = stringResource(Res.string.ap_book_anyway), no = stringResource(Res.string.ap_other_time),
            onYes = { actions.save(confirmed = true) }, onNo = actions::dismissClash,
        )
    }
}
