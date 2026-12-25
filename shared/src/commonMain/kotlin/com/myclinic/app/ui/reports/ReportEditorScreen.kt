package com.myclinic.app.ui.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.components.AppTextField
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.PlatformBackHandler
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.currentAppLanguage
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.patients.AllergyBanner
import com.myclinic.app.ui.patients.DateField
import com.myclinic.app.ui.patients.HospitalField
import com.myclinic.app.ui.patients.formatDate
import com.myclinic.app.ui.prescriptions.AskDialog
import com.myclinic.app.ui.prescriptions.ChoiceChips
import com.myclinic.app.ui.prescriptions.HelpText
import com.myclinic.app.ui.prescriptions.PaperPages
import com.myclinic.app.ui.prescriptions.RxScaffold
import com.myclinic.app.ui.prescriptions.SectionTitle
import com.myclinic.app.ui.prescriptions.SwitchRow
import com.myclinic.domain.report.ReportFieldSpec
import com.myclinic.domain.report.ReportFieldType
import com.myclinic.domain.report.ReportKind
import com.myclinic.domain.report.Reports
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun ReportEditorScreen(
    onClose: () -> Unit,
    onSetup: () -> Unit,
    onIssued: (String) -> Unit,
    viewModel: ReportEditorViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var askLeave by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        viewModel.refreshSetup()
        onPauseOrDispose { }
    }
    LaunchedEffect(state.issuedId) { state.issuedId?.let(onIssued) }
    val back = {
        when {
            state.working || state.issuedId != null -> Unit
            state.preview != null -> viewModel.closePreview()
            state.typed -> askLeave = true
            else -> onClose()
        }
    }
    PlatformBackHandler(onBack = back)

    if (state.preview != null) {
        RxScaffold(stringResource(Res.string.rx_preview), back) {
            PaperPages(state.preview.orEmpty())
            ErrorMessage(state.error?.message())
            HelpText(stringResource(if (state.replaces != null) Res.string.rep_replace_hint else Res.string.rx_locked_hint))
            PrimaryButton(stringResource(Res.string.rx_issue), viewModel::issue, loading = state.working)
            SecondaryButton(stringResource(Res.string.edit), viewModel::closePreview, enabled = !state.working)
        }
    } else {
        Editor(state, viewModel, back, onSetup)
    }

    if (askLeave) {
        AskDialog(
            stringResource(Res.string.rx_discard_title), stringResource(Res.string.rep_discard_body),
            stringResource(Res.string.rx_leave), stringResource(Res.string.cancel),
            onYes = { askLeave = false; onClose() }, onNo = { askLeave = false },
        )
    }
    if (state.askAllergy) {
        val names = state.allergyMatches.joinToString(", ") { it.allergen }
        AskDialog(
            stringResource(Res.string.rep_allergy_title), stringResource(Res.string.rx_allergy_confirm_body, names),
            stringResource(Res.string.rep_allergy_yes), stringResource(Res.string.edit),
            onYes = { viewModel.preview(allergyConfirmed = true) }, onNo = viewModel::dismissAllergyQuestion,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(state: ReportEditorState, viewModel: ReportEditorViewModel, onBack: () -> Unit, onSetup: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    // A choice that starts the text again, waiting for a yes.
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun choose(action: () -> Unit) { if (state.typed) pending = action else action() }
    val lang = currentAppLanguage()

    RxScaffold(stringResource(if (state.replaces != null) Res.string.rep_correct else Res.string.rep_new), onBack) {
        val record = state.record
        if (state.loading || (state.setup == null && state.setupError == null)) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (record == null) {
            ErrorMessage(stringResource(Res.string.patient_not_found))
            return@RxScaffold
        }
        Text(record.patient.fullName, style = MaterialTheme.typography.titleLarge)
        AllergyBanner(record.allergies)
        if (!state.verified) MessageCard(stringResource(Res.string.rep_not_verified))
        state.setupError?.let {
            ErrorMessage(it.message())
            SecondaryButton(stringResource(Res.string.retry), viewModel::refreshSetup)
        }
        if (state.setup != null && !state.ready) {
            MessageCard(
                stringResource(Res.string.rx_setup_missing),
                container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            PrimaryButton(stringResource(Res.string.rx_setup_open), onSetup)
            return@RxScaffold
        }

        if (state.replaces != null) {
            HelpText(stringResource(Res.string.rep_replace_hint))
        } else {
            ChoiceChips(ReportKind.LABELS.map { (k, l) -> k to l.get(lang) }, state.kind) { k -> if (k != state.kind) choose { viewModel.onKind(k) } }
            if (state.kind == ReportKind.OPERATION) {
                val cases = record.surgicalCases.filter { it.status != "cancelled" }
                if (cases.isEmpty()) HelpText(stringResource(Res.string.rep_no_case)) else {
                    SectionTitle(stringResource(Res.string.rep_which_case))
                    ChoiceChips(
                        cases.map { c -> c.id to listOfNotNull(c.plannedOperation ?: c.diagnosis, formatDate(c.operationDate ?: c.plannedDate)).joinToString(" · ") },
                        state.caseId,
                    ) { id -> if (id != state.caseId) choose { viewModel.onCase(id) } }
                }
            } else {
                if (record.admissions.isEmpty()) HelpText(stringResource(Res.string.rep_no_stay)) else {
                    SectionTitle(stringResource(Res.string.rep_which_stay))
                    ChoiceChips(
                        record.admissions.map { a -> a.id to listOfNotNull(a.hospital, formatDate(a.admittedOn)).joinToString(" · ") }, state.stayId,
                    ) { id -> if (id != state.stayId) choose { viewModel.onStay(id) } }
                    if (state.stay?.isCurrent == true) MessageCard(
                        stringResource(Res.string.rep_no_date_out),
                        container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
        if (state.kind == ReportKind.DISCHARGE) {
            SectionTitle(stringResource(Res.string.rep_language))
            ChoiceChips(listOf("ar" to "العربية", "en" to "English"), state.summaryLanguage, viewModel::onLanguage)
        }

        if (state.templates.isNotEmpty()) {
            SectionTitle(stringResource(Res.string.rx_templates))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.templates.forEach { t ->
                    AssistChip(onClick = { viewModel.useTemplate(t) }, label = { Text(t.name) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
        if (state.fromTemplate) {
            MessageCard(
                stringResource(Res.string.rep_template_check),
                container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }

        Reports.fields(state.kind).forEach { f -> ReportFieldEditor(f, state, viewModel, lang) }

        if (Reports.templateFields(state.kind, state.values).isNotEmpty()) {
            TextButton(onClick = { naming = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.rx_save_template)) }
        }
        if (state.templateSaved) HelpText(stringResource(Res.string.rx_template_saved))
        if (state.setup?.canSign == true) {
            SwitchRow(stringResource(Res.string.rx_print_signature), state.printSignature, viewModel::onPrintSignature)
        }
        if (state.missing.isNotEmpty()) ErrorMessage(stringResource(Res.string.fix_errors))
        ErrorMessage(state.error?.message())
        PrimaryButton(stringResource(Res.string.rx_preview), { viewModel.preview() }, loading = state.working, enabled = state.canWrite)
        TextButton(onClick = onSetup, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.rx_setup_title)) }
    }

    pending?.let { action ->
        AskDialog(
            stringResource(Res.string.rep_restart_title), stringResource(Res.string.rep_restart_body),
            stringResource(Res.string.rep_restart_yes), stringResource(Res.string.cancel),
            onYes = { pending = null; action() }, onNo = { pending = null },
        )
    }
    LaunchedEffect(state.templateSaved) { if (state.templateSaved) naming = false }
    if (naming) {
        var name by remember { mutableStateOf("") }
        val close = { naming = false; viewModel.clearTemplateMessages() }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(Res.string.rx_save_template)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(Res.string.rep_template_help))
                    AppTextField(name, { name = it.take(80); viewModel.clearTemplateMessages() }, stringResource(Res.string.rx_template_name),
                        error = if (state.templateNameTaken) stringResource(Res.string.rx_template_exists) else null)
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.saveTemplate(name) }, enabled = name.isNotBlank()) { Text(stringResource(Res.string.save)) } },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportFieldEditor(f: ReportFieldSpec, state: ReportEditorState, viewModel: ReportEditorViewModel, lang: String) {
    val label = f.label.get(lang) + if (f.required) " *" else ""
    val value = state.values[f.key].orEmpty()
    val error = if (f.key in state.missing) stringResource(Res.string.field_required) else null
    val set: (String) -> Unit = { viewModel.onValue(f.key, it) }
    when {
        f.key == "hospital" -> HospitalField(label, value, error, state.setup?.hospitalSuggestions(value).orEmpty(), set)
        f.type == ReportFieldType.DATE -> DateField(label, value, error, withTime = false, onChange = set)
        f.type == ReportFieldType.LINE -> AppTextField(value, set, label, error = error)
        else -> OutlinedTextField(
            value, set, label = { Text(label) }, minLines = 3, isError = error != null, supportingText = error?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    @Composable
    fun Fill(text: String, onClick: () -> Unit) =
        AssistChip(onClick = onClick, label = { Text(text) }, modifier = Modifier.heightIn(min = 48.dp))
    when (f.key) {
        "medicines" -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.lastPrescription?.let { rx ->
                    Fill(stringResource(Res.string.rep_from_prescription, formatDate(rx.issuedAt ?: rx.createdAt).orEmpty())) { viewModel.addLastPrescription() }
                }
                if (state.takesMedicines) Fill(stringResource(Res.string.rep_from_history), viewModel::addCurrentMedicines)
            }
            val matches = state.allergyMatches
            if (matches.isNotEmpty()) MessageCard(stringResource(Res.string.rx_allergy_match, matches.joinToString(", ") { it.allergen }))
            HelpText(stringResource(Res.string.rep_medicines_help))
        }
        "warning_signs" -> if (value.isBlank()) Fill(stringResource(Res.string.rep_common_warnings), viewModel::addCommonWarnings)
    }
}
