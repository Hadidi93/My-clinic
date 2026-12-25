package com.myclinic.app.ui.patients

import com.myclinic.shared.resources.*
import org.koin.compose.viewmodel.koinViewModel
import com.myclinic.app.ui.components.PlatformBackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.SecureScreen
import com.myclinic.app.ui.components.currentAppLanguage
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.files.AttachFileButtons
import com.myclinic.app.ui.files.FileItem
import com.myclinic.app.ui.files.FileList
import androidx.compose.material3.LinearProgressIndicator
import com.myclinic.domain.forms.Vocabulary
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.key
import com.myclinic.domain.forms.FieldType
import com.myclinic.domain.forms.FormSpec
import com.myclinic.domain.record.Attachment
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.FamilyHistoryItem
import com.myclinic.domain.record.MedicalCondition
import com.myclinic.domain.record.Medication
import com.myclinic.domain.record.PresentingComplaint
import com.myclinic.domain.record.RecordEntry
import com.myclinic.domain.record.SurgicalHistoryItem
import androidx.compose.material.icons.filled.Delete

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntryFormScreen(
    onClose: () -> Unit,
    onOpenFile: (Attachment) -> Unit,
    viewModel: EntryFormViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val lang = currentAppLanguage()

    val scroll = rememberScrollState()
    LaunchedEffect(state.finished) { if (state.finished) onClose() }
    // A new blank form after "Save and add another": back to the first field.
    LaunchedEffect(state.formRound) { if (state.formRound > 0) scroll.animateScrollTo(0) }
    val saveLabel = stringResource(if (state.addedInSession.isNotEmpty() && !state.hasChanges) Res.string.done else Res.string.save)
    val requestClose: () -> Unit = {
        if (state.hasChanges) {
            confirmDiscard = true
        } else {
            onClose()
        }
    }
    PlatformBackHandler(onBack = requestClose)

    SecureScreen {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            when {
                                !viewModel.isDocument -> Vocabulary.section(viewModel.table).get(lang)
                                viewModel.isNew -> stringResource(Res.string.document_add_title)
                                else -> stringResource(Res.string.document_edit_title)
                            },
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = requestClose) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(Res.string.cancel))
                        }
                    },
                    actions = {
                        if (!viewModel.isNew && viewModel.table != RecordTable.PATIENTS) {
                            IconButton(onClick = { confirmDelete = true }) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(Res.string.delete_entry))
                            }
                        }
                        if (state.departmentResult == null) {
                            TextButton(onClick = viewModel::save, enabled = !state.saving && !state.loading && !state.readingFile) {
                                Text(saveLabel)
                            }
                        }
                    },
                )
            },
        ) { padding ->
            if (state.loading) {
                FullScreenLoading()
            } else Column(Modifier.fillMaxSize().padding(padding)) {
                AllergyBanner(state.allergies)
                Column(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .imePadding()
                        .verticalScroll(scroll)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val departmentResult = state.departmentResult
                    if (departmentResult != null) {
                        // Uploaded by the lab/radiology department: shown as it was sent, never edited.
                        MessageCard(
                            title = stringResource(Res.string.result_from_department),
                            body = stringResource(Res.string.result_from_department_body),
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        ResultDetails(departmentResult, state.attachments, onOpenFile)
                    } else {
                        val context = FieldContext(
                            surgicalCases = state.surgicalCases,
                            openRequests = state.openRequests,
                            hospitals = { state.setup?.hospitalSuggestions(it).orEmpty() },
                            facilities = state.facilities,
                            onAddFacility = viewModel::addFacility,
                            onRequestPicked = viewModel::onRequestPicked,
                        )
                        if (state.addedInSession.isNotEmpty()) {
                            AddedEntriesCard(
                                entries = state.addedInSession.map { it.id to entrySummary(viewModel.spec, it.values) },
                                onRemove = viewModel::removeAdded,
                            )
                        }
                        // Keyed by round so pickers and search boxes start empty for the next entry.
                        key(state.formRound) {
                            viewModel.spec.fields.forEach { field ->
                                FieldEditor(
                                    field = field,
                                    values = state.values,
                                    error = state.errors[field.key],
                                    context = context,
                                    onValue = viewModel::onValue,
                                    onValues = viewModel::onValues,
                                )
                            }
                        }
                        state.duplicateOf?.let { dup ->
                            MessageCard(
                                title = stringResource(Res.string.duplicate_title),
                                body = stringResource(Res.string.duplicate_body, existingSummary(dup)),
                                container = MaterialTheme.colorScheme.tertiaryContainer,
                                content = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                        if (viewModel.canAttachFiles) {
                            Text(stringResource(Res.string.files_title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(if (viewModel.isDocument) Res.string.document_files_help else Res.string.files_help), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FileList(
                                items = state.attachments.map { it.toFileItem() },
                                onOpen = { item -> state.attachments.firstOrNull { it.id == item.key }?.let(onOpenFile) },
                                onRemove = { item -> viewModel.removeAttachment(item.key) },
                            )
                            val waiting = stringResource(Res.string.file_will_attach)
                            val photo = stringResource(Res.string.file_photo)
                            FileList(
                                items = state.newFiles.mapIndexed { i, f ->
                                    FileItem(i.toString(), f.fileName ?: photo, f.isPdf, note = waiting)
                                },
                                onOpen = null,
                                onRemove = { item -> viewModel.removeNewFile(item.key.toInt()) },
                            )
                            if (state.readingFile) LinearProgressIndicator(Modifier.fillMaxWidth())
                            AttachFileButtons(onFile = viewModel::onFile, enabled = !state.readingFile)
                            if (state.fileMissing) ErrorMessage(stringResource(Res.string.document_file_missing))
                        } else if (viewModel.isDocument) {
                            // Editing: the paper itself can be opened but not swapped.
                            FileList(
                                items = state.attachments.map { it.toFileItem() },
                                onOpen = { item -> state.attachments.firstOrNull { it.id == item.key }?.let(onOpenFile) },
                            )
                        }
                        state.error?.let { ErrorMessage(it.message()) }
                        if (state.errors.isNotEmpty()) ErrorMessage(stringResource(Res.string.fix_errors))
                        PrimaryButton(saveLabel, onClick = viewModel::save, loading = state.saving,
                            enabled = !state.readingFile)
                        if (viewModel.canAddAnother) {
                            SecondaryButton(stringResource(Res.string.save_and_add_another), onClick = viewModel::saveAndAddAnother,
                                enabled = !state.saving && !state.readingFile)
                        }
                    }
                    if (!viewModel.isNew && viewModel.table != RecordTable.PATIENTS) {
                        SecondaryButton(stringResource(Res.string.delete_entry), onClick = { confirmDelete = true })
                    }
                }
            }
        }

        if (confirmDiscard) {
            AlertDialog(
                onDismissRequest = { confirmDiscard = false },
                title = { Text(stringResource(Res.string.unsaved_changes_title)) },
                confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text(stringResource(Res.string.discard)) } },
                dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(Res.string.keep_editing)) } },
            )
        }
        if (state.confirmDuplicate != null) {
            val dup = state.duplicateOf
            AlertDialog(
                onDismissRequest = viewModel::dismissDuplicate,
                title = { Text(stringResource(Res.string.duplicate_title)) },
                text = {
                    Text(stringResource(Res.string.duplicate_confirm, dup?.let { existingSummary(it) }.orEmpty()),
                        style = MaterialTheme.typography.bodyMedium)
                },
                confirmButton = { TextButton(onClick = viewModel::confirmDuplicateSave) { Text(stringResource(Res.string.save_anyway)) } },
                dismissButton = { TextButton(onClick = viewModel::dismissDuplicate) { Text(stringResource(Res.string.keep_editing)) } },
            )
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text(stringResource(Res.string.delete_entry)) },
                text = { Text(stringResource(Res.string.delete_entry_confirm), style = MaterialTheme.typography.bodyMedium) },
                confirmButton = { TextButton(onClick = { confirmDelete = false; viewModel.markDeleted() }) { Text(stringResource(Res.string.confirm)) } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(Res.string.cancel)) } },
            )
        }
    }
}

/** The entries saved so far with "Save and add another", so the doctor sees what is already in (and can undo one). */
@Composable
private fun AddedEntriesCard(entries: List<Pair<String, String>>, onRemove: (String) -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(Res.string.added_just_now), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            entries.forEach { (id, line) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { onRemove(id) }) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(Res.string.remove_added_entry, line))
                    }
                }
            }
            Text(stringResource(Res.string.entry_added_next), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/** "Metformin · 500 mg", "Father · Diabetes": the required fields, plus the next short text when there is only one. */
@Composable
private fun entrySummary(spec: FormSpec, values: Map<String, String>): String {
    val shown = setOf(FieldType.TEXT, FieldType.CONDITION, FieldType.CHOICE)
    val required = spec.fields.filter { it.required && it.type in shown }
    val fields = if (required.size > 1) required else required + spec.fields.filter { !it.required && it.type == FieldType.TEXT }.take(1)
    return fields.mapNotNull { f ->
        val v = values[f.key]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (f.type == FieldType.CHOICE) optionLabel(v) ?: v else v
    }.joinToString(" · ")
}

/** How an existing entry is named in the duplicate warning. */
@Composable
private fun existingSummary(entry: RecordEntry): String = when (entry) {
    is PresentingComplaint -> listOf(entry.complaint)
    is MedicalCondition -> listOf(entry.name)
    is SurgicalHistoryItem -> listOfNotNull(entry.procedure, formatDate(entry.performedOn))
    is Medication -> listOfNotNull(entry.name, entry.dose?.takeIf { it.isNotBlank() })
    is Allergy -> listOf(entry.allergen)
    is com.myclinic.domain.record.HospitalAdmission -> listOfNotNull(entry.hospital, formatDate(entry.admittedOn))
    is FamilyHistoryItem -> listOfNotNull(optionLabel(entry.relation), entry.condition)
    else -> emptyList()
}.joinToString(" · ")
