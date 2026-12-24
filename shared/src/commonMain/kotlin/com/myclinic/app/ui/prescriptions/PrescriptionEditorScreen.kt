package com.myclinic.app.ui.prescriptions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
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
import com.myclinic.domain.forms.Localized
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxRules
import com.myclinic.domain.prescription.RxText
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun PrescriptionEditorScreen(
    onClose: () -> Unit,
    onSetup: () -> Unit,
    onIssued: (String) -> Unit,
    viewModel: PrescriptionEditorViewModel = koinViewModel(),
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
            state.draft != null -> viewModel.closeDraft()
            state.preview != null -> viewModel.closePreview()
            state.items.isNotEmpty() -> askLeave = true
            else -> onClose()
        }
    }
    PlatformBackHandler(onBack = back)

    val draft = state.draft
    when {
        draft != null -> MedicineEditor(state, draft, viewModel, back)
        state.preview != null -> Preview(state, viewModel, back)
        else -> Editor(state, viewModel, back, onSetup)
    }

    if (askLeave) {
        AskDialog(
            stringResource(Res.string.rx_discard_title), stringResource(Res.string.rx_discard_body),
            stringResource(Res.string.rx_leave), stringResource(Res.string.cancel),
            onYes = { askLeave = false; onClose() }, onNo = { askLeave = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(state: RxEditorState, viewModel: PrescriptionEditorViewModel, onBack: () -> Unit, onSetup: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    RxScaffold(stringResource(Res.string.rx_new), onBack) {
        val record = state.record
        if (state.loading || (state.setup == null && state.setupError == null)) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (record == null) {
            ErrorMessage(stringResource(Res.string.rx_not_found))
            return@RxScaffold
        }
        Text(record.patient.fullName, style = MaterialTheme.typography.titleLarge)
        AllergyBanner(record.allergies)
        if (!state.verified) MessageCard(stringResource(Res.string.rx_not_verified))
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

        SectionTitle(stringResource(Res.string.rx_templates))
        val templates = state.setup?.templates.orEmpty()
        if (templates.isEmpty()) HelpText(stringResource(Res.string.rx_no_templates))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            templates.forEach { t ->
                AssistChip(onClick = { viewModel.useTemplate(t) }, label = { Text(t.name) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        if (state.fromTemplate) {
            MessageCard(
                stringResource(Res.string.rx_template_check),
                container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }

        SectionTitle(stringResource(Res.string.rx_medicines))
        if (state.items.isEmpty()) HelpText(stringResource(Res.string.rx_no_medicines))
        state.items.forEachIndexed { i, item -> MedicineCard(i, item, state, viewModel) }
        if (state.tooMany) ErrorMessage(stringResource(Res.string.rx_too_many, RxRules.MAX_ITEMS))
        SecondaryButton(stringResource(Res.string.rx_add_medicine), viewModel::addMedicine)
        if (state.items.isNotEmpty()) {
            TextButton(onClick = { naming = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(Res.string.rx_save_template))
            }
        }
        if (state.templateSaved) HelpText(stringResource(Res.string.rx_template_saved))

        SectionTitle(stringResource(Res.string.rx_options))
        SwitchRow(stringResource(Res.string.rx_print_diagnosis), state.printDiagnosis, viewModel::onPrintDiagnosis)
        if (state.printDiagnosis) {
            AppTextField(state.diagnosis, viewModel::onDiagnosis, stringResource(Res.string.rx_diagnosis))
        }
        if (state.setup?.canSign == true) {
            SwitchRow(stringResource(Res.string.rx_print_signature), state.printSignature, viewModel::onPrintSignature)
        }
        DateField(stringResource(Res.string.rx_follow_up), state.followUpOn, error = null, withTime = false, onChange = viewModel::onFollowUp)
        OutlinedTextField(
            state.notes, viewModel::onNotes, label = { Text(stringResource(Res.string.rx_general_note)) },
            minLines = 2, modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow(stringResource(Res.string.rx_add_history), state.addToHistory, viewModel::onAddToHistory)

        ErrorMessage(state.error?.message())
        PrimaryButton(stringResource(Res.string.rx_preview), viewModel::preview, loading = state.working, enabled = state.canIssue)
        TextButton(onClick = onSetup, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.rx_setup_title)) }
    }

    LaunchedEffect(state.templateSaved) { if (state.templateSaved) naming = false }
    if (naming) {
        var name by remember { mutableStateOf("") }
        val close = { naming = false; viewModel.clearTemplateMessages() }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(Res.string.rx_save_template)) },
            text = {
                AppTextField(name, { name = it.take(80); viewModel.clearTemplateMessages() }, stringResource(Res.string.rx_template_name),
                    error = if (state.templateNameTaken) stringResource(Res.string.rx_template_exists) else null)
            },
            confirmButton = { TextButton(onClick = { viewModel.saveTemplate(name) }, enabled = name.isNotBlank()) { Text(stringResource(Res.string.save)) } },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}

@Composable
private fun MedicineCard(index: Int, item: RxItem, state: RxEditorState, viewModel: PrescriptionEditorViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { viewModel.editMedicine(index) }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("${index + 1}. ${item.name}", style = MaterialTheme.typography.titleSmall)
                RxText.instructions(item, state.language).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                when {
                    state.needsConfirmation(item) ->
                        Text(stringResource(Res.string.rx_allergy_unconfirmed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                    item.allergyConfirmed ->
                        Text(stringResource(Res.string.rx_allergy_confirmed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                }
            }
            IconButton(onClick = { viewModel.removeMedicine(index) }) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(Res.string.rx_delete_item, item.name))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MedicineEditor(state: RxEditorState, draft: RxDraft, viewModel: PrescriptionEditorViewModel, onBack: () -> Unit) {
    val lang = currentAppLanguage()
    fun options(map: Map<String, Localized>) = map.map { (code, text) -> code to text.get(lang) }
    val item = draft.item
    val matches = state.matches(item.name)

    RxScaffold(stringResource(if (draft.index == null) Res.string.rx_add_medicine else Res.string.rx_edit_medicine), onBack) {
        AllergyBanner(state.allergies)
        AppTextField(
            item.name, viewModel::onName, stringResource(Res.string.rx_medicine_name),
            error = if (draft.showErrors && item.name.isBlank()) stringResource(Res.string.rx_medicine_missing) else null,
        )
        if (matches.isNotEmpty()) {
            MessageCard(stringResource(Res.string.rx_allergy_match, matches.joinToString(", ") { it.allergen }))
        }
        val known = state.setup?.suggestions(item.name).orEmpty().filter { it.name != item.name }
        if (known.isNotEmpty() && !draft.reused) {
            HelpText(stringResource(Res.string.rx_my_medicines))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                known.forEach { k ->
                    AssistChip(onClick = { viewModel.pickKnown(k) }, label = { Text(k.name) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
        if (draft.reused) {
            MessageCard(
                stringResource(Res.string.rx_check_reused),
                container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        AppTextField(item.dose.orEmpty(), viewModel::onDose, stringResource(Res.string.rx_dose))
        SectionTitle(stringResource(Res.string.rx_how_often))
        ChoiceChips(options(RxText.FREQUENCIES), item.frequency, viewModel::onFrequency)
        SectionTitle(stringResource(Res.string.rx_when))
        ChoiceChips(options(RxText.TIMINGS), item.timing, viewModel::onTiming)
        SectionTitle(stringResource(Res.string.rx_for_how_long))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                item.duration?.toString().orEmpty(), viewModel::onDuration, singleLine = true, modifier = Modifier.weight(0.3f),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Column(Modifier.weight(0.7f)) {
                ChoiceChips(options(RxText.UNITS), item.durationUnit ?: "days", viewModel::onDurationUnit)
            }
        }
        AppTextField(item.note.orEmpty(), viewModel::onNote, stringResource(Res.string.rx_note))
        RxText.instructions(RxRules.clean(item), state.language).takeIf { it.isNotEmpty() }?.let {
            HelpText(stringResource(Res.string.rx_patient_reads))
            Text(it, style = MaterialTheme.typography.titleMedium)
        }
        HelpText(stringResource(Res.string.rx_allergy_limits))
        PrimaryButton(stringResource(Res.string.done), { viewModel.saveMedicine() })
    }

    if (draft.askAllergy) {
        AskDialog(
            stringResource(Res.string.rx_allergy_confirm_title),
            stringResource(Res.string.rx_allergy_confirm_body, matches.joinToString(", ") { it.allergen }),
            yes = stringResource(Res.string.rx_add_anyway), no = stringResource(Res.string.rx_choose_another),
            onYes = { viewModel.saveMedicine(confirmed = true) }, onNo = viewModel::dismissAllergyQuestion,
        )
    }
}

@Composable
private fun Preview(state: RxEditorState, viewModel: PrescriptionEditorViewModel, onBack: () -> Unit) {
    RxScaffold(stringResource(Res.string.rx_preview), onBack) {
        PaperPages(state.preview.orEmpty())
        ErrorMessage(state.error?.message())
        HelpText(stringResource(Res.string.rx_locked_hint))
        PrimaryButton(stringResource(Res.string.rx_issue), viewModel::issue, loading = state.working)
        SecondaryButton(stringResource(Res.string.edit), viewModel::closePreview, enabled = !state.working)
    }
}
