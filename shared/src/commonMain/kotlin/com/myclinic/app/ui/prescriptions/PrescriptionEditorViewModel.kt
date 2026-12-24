package com.myclinic.app.ui.prescriptions

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.prescription.PrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionSetupRepository
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.data.toDataError
import com.myclinic.app.ui.navigation.NewPrescriptionRoute
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.prescription.AllergyCheck
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxRules
import com.myclinic.domain.prescription.RxTemplate
import com.myclinic.domain.prescription.RxText
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.PatientSearch
import com.myclinic.domain.record.RecordJson
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid

/** The medicine being typed. [index] is its place in the list, null for a new one. */
data class RxDraft(
    val index: Int? = null,
    val item: RxItem = RxItem(name = ""),
    /** Filled in from the doctor's own list: remind them to check it. */
    val reused: Boolean = false,
    val showErrors: Boolean = false,
    val askAllergy: Boolean = false,
)

data class RxEditorState(
    val loading: Boolean = true,
    val record: PatientRecord? = null,
    val verified: Boolean = false,
    val setup: PrescriptionSetup? = null,
    val setupError: DataError? = null,
    val items: List<RxItem> = emptyList(),
    val draft: RxDraft? = null,
    val fromTemplate: Boolean = false,
    val printDiagnosis: Boolean = false,
    val diagnosis: String = "",
    val printSignature: Boolean = false,
    val addToHistory: Boolean = true,
    val followUpOn: String = "",
    val notes: String = "",
    val tooMany: Boolean = false,
    val templateNameTaken: Boolean = false,
    val templateSaved: Boolean = false,
    val working: Boolean = false,
    val preview: List<ImageBitmap>? = null,
    val error: DataError? = null,
    val issuedId: String? = null,
) {
    val allergies: List<Allergy> get() = record?.allergies.orEmpty()
    val language: String get() = setup?.letterhead?.language ?: "ar"
    val ready: Boolean get() = setup?.letterhead?.isReady == true
    fun matches(name: String): List<Allergy> = AllergyCheck.matches(name, allergies)
    fun needsConfirmation(item: RxItem): Boolean = !item.allergyConfirmed && matches(item.name).isNotEmpty()
    /** Everything is in order for the paper to be made. */
    val canIssue: Boolean
        get() = verified && ready && record != null && !record.patient.isDeleted && items.isNotEmpty() && items.none(::needsConfirmation)
}

/** Writing a prescription. Nothing is stored until "Issue"; after that it is locked. */
class PrescriptionEditorViewModel(
    savedStateHandle: SavedStateHandle,
    private val patients: PatientRepository,
    private val doctors: DoctorRepository,
    private val setups: PrescriptionSetupRepository,
    private val paper: PrescriptionPaper,
) : ViewModel() {
    private val patientId: String = checkNotNull(savedStateHandle.get<String>(NewPrescriptionRoute::patientId.name))
    private val _state = MutableStateFlow(RxEditorState())
    val state: StateFlow<RxEditorState> = _state.asStateFlow()
    private var previewed: Prescription? = null
    private var optionsSet = false

    init {
        viewModelScope.launch {
            patients.record(patientId).collect { record ->
                _state.update {
                    it.copy(record = record, loading = false,
                        diagnosis = if (it.record == null) record?.patient?.primaryDiagnosis.orEmpty() else it.diagnosis)
                }
            }
        }
        viewModelScope.launch {
            doctors.myProfile.collect { me ->
                _state.update { it.copy(verified = me?.verificationStatus == VerificationStatus.VERIFIED) }
            }
        }
    }

    /** Called whenever the screen is shown, also when coming back from setting up the paper. */
    fun refreshSetup() {
        viewModelScope.launch {
            setups.load()
                .onSuccess { applySetup(it) }
                .onFailure { e -> _state.update { it.copy(setupError = if (it.setup == null) e.toDataError() else null) } }
        }
    }

    private fun applySetup(setup: PrescriptionSetup) {
        val first = !optionsSet
        if (setup.letterhead.isReady) optionsSet = true
        _state.update {
            it.copy(
                setup = setup, setupError = null,
                // The doctor's usual choices, once; later switches on this screen are kept.
                printDiagnosis = if (first) setup.letterhead.showDiagnosis else it.printDiagnosis,
                printSignature = if (first) setup.canSign else it.printSignature && setup.canSign,
            )
        }
    }

    // ---- one medicine
    fun addMedicine() = edit { if (it.items.size >= RxRules.MAX_ITEMS) it.copy(tooMany = true) else it.copy(draft = RxDraft()) }
    fun editMedicine(index: Int) = edit { it.copy(draft = RxDraft(index, it.items[index])) }
    fun removeMedicine(index: Int) = edit { it.copy(items = it.items.filterIndexed { i, _ -> i != index }, tooMany = false) }
    fun closeDraft() = _state.update { it.copy(draft = null) }

    fun onName(v: String) = draft { d ->
        // A different medicine needs its own look at the allergies.
        d.copy(item = d.item.copy(name = v.take(RxRules.MAX_NAME), allergyConfirmed = false), reused = false)
    }

    fun pickKnown(known: RxItem) = draft { it.copy(item = known.copy(allergyConfirmed = false), reused = true) }
    fun onDose(v: String) = item { it.copy(dose = v.take(RxRules.MAX_DOSE)) }
    fun onFrequency(v: String) = item { it.copy(frequency = v.takeIf { _ -> it.frequency != v }) }
    fun onTiming(v: String) = item { it.copy(timing = v.takeIf { _ -> it.timing != v }) }
    fun onNote(v: String) = item { it.copy(note = v.take(RxRules.MAX_NOTE)) }
    fun onDurationUnit(v: String) = item { it.copy(durationUnit = v) }
    fun onDuration(v: String) = item {
        val n = v.normalizeDigits().filter { c -> c.isDigit() }.take(3).toIntOrNull()
        it.copy(duration = n?.coerceAtMost(RxRules.MAX_DURATION)?.takeIf { d -> d > 0 }, durationUnit = it.durationUnit ?: "days")
    }

    /** Puts the medicine on the prescription; with a recorded allergy only after [confirmed]. */
    fun saveMedicine(confirmed: Boolean = false) = edit { s ->
        val d = s.draft ?: return@edit s
        val item = RxRules.clean(d.item)
        when {
            item.name.isEmpty() -> s.copy(draft = d.copy(showErrors = true))
            !confirmed && s.needsConfirmation(item) -> s.copy(draft = d.copy(askAllergy = true))
            else -> {
                val done = item.copy(allergyConfirmed = item.allergyConfirmed || confirmed)
                s.copy(draft = null, items = if (d.index == null) s.items + done else s.items.mapIndexed { i, old -> if (i == d.index) done else old })
            }
        }
    }

    fun dismissAllergyQuestion() = _state.update { it.copy(draft = it.draft?.copy(askAllergy = false)) }

    // ---- templates
    fun useTemplate(template: RxTemplate) = edit { s ->
        if (s.items.size + template.items.size > RxRules.MAX_ITEMS) {
            s.copy(tooMany = true)
        } else {
            s.copy(items = s.items + template.items.map { it.copy(allergyConfirmed = false) }, fromTemplate = true, tooMany = false)
        }
    }

    fun saveTemplate(name: String) {
        val title = name.trim().take(80)
        val s = _state.value
        if (title.isEmpty() || s.items.isEmpty()) return
        if (s.setup?.templates.orEmpty().any { PatientSearch.normalize(it.name) == PatientSearch.normalize(title) }) {
            _state.update { it.copy(templateNameTaken = true) }
            return
        }
        val template = RxTemplate(Uuid.random().toString(), title, s.items.map { it.copy(allergyConfirmed = false, instructions = "") })
        viewModelScope.launch {
            setups.save { it.copy(templates = (listOf(template) + it.templates).take(RxRules.MAX_TEMPLATES)) }
                .onSuccess { saved -> _state.update { it.copy(setup = saved, templateNameTaken = false, templateSaved = true) } }
                .onFailure { e -> _state.update { it.copy(error = e.toDataError()) } }
        }
    }

    fun clearTemplateMessages() = _state.update { it.copy(templateNameTaken = false, templateSaved = false) }

    // ---- the rest of the paper
    fun onPrintDiagnosis(v: Boolean) = edit { it.copy(printDiagnosis = v) }
    fun onDiagnosis(v: String) = edit { it.copy(diagnosis = v.take(200)) }
    fun onPrintSignature(v: Boolean) = edit { it.copy(printSignature = v && it.setup?.canSign == true) }
    fun onAddToHistory(v: Boolean) = edit { it.copy(addToHistory = v) }
    fun onFollowUp(v: String) = edit { it.copy(followUpOn = v) }
    fun onNotes(v: String) = edit { it.copy(notes = v.take(RxRules.MAX_NOTES)) }

    fun preview() {
        val s = _state.value
        val setup = s.setup ?: return
        val record = s.record ?: return
        if (!s.canIssue || s.working) return
        val rx = Prescription(
            id = Uuid.random().toString(),
            patientId = patientId,
            issuedAt = Dates.nowIso(),
            language = s.language,
            patientAge = Dates.age(record.patient.dateOfBirth, record.patient.ageYears, Dates.today()),
            diagnosis = RxRules.clean(s.diagnosis).takeIf { s.printDiagnosis && it.isNotEmpty() },
            items = s.items.map { it.copy(instructions = RxText.instructions(it, s.language)) },
            notes = RxRules.clean(s.notes).ifEmpty { null },
            followUpOn = s.followUpOn.ifEmpty { null },
            letterhead = setup.letterhead,
            signed = s.printSignature && setup.canSign,
        )
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val pages = paper.pages(paper.pdf(rx, record.patient.fullName, setup))
                previewed = rx
                _state.update { it.copy(working = false, preview = pages) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = DataError.UNKNOWN) }
            }
        }
    }

    fun closePreview() {
        previewed = null
        _state.update { it.copy(preview = null) }
    }

    /** Saves exactly what was previewed. */
    fun issue() {
        val s = _state.value
        val rx = previewed ?: return
        if (!s.canIssue || s.working || s.issuedId != null) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                patients.saveChanges(
                    RecordTable.PRESCRIPTIONS, patientId, rx.id,
                    buildJsonObject {
                        put("issued_at", Dates.nowIso())
                        put("language", rx.language)
                        put("patient_age", rx.patientAge)
                        put("diagnosis", rx.diagnosis)
                        put("items", RecordJson.encodeToJsonElement(ListSerializer(RxItem.serializer()), rx.items))
                        put("notes", rx.notes)
                        put("follow_up_on", rx.followUpOn)
                        put("letterhead", RecordJson.encodeToJsonElement(com.myclinic.domain.prescription.Letterhead.serializer(), rx.letterhead))
                        put("signed", rx.signed)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = e.toDataError()) }
                return@launch
            }
            // The prescription is safely stored; the rest is convenience and must not look like a failure.
            runCatching { if (s.addToHistory) addToDrugHistory(rx, s.record) }.onFailure { if (it is CancellationException) throw it }
            setups.save { it.remember(rx.items) }
            _state.update { it.copy(working = false, issuedId = rx.id) }
        }
    }

    private suspend fun addToDrugHistory(rx: Prescription, record: PatientRecord?) {
        val taking = record?.medications.orEmpty().filter { it.isCurrent }.map { PatientSearch.normalize(it.name) }.toMutableSet()
        rx.items.forEach { item ->
            if (!taking.add(PatientSearch.normalize(item.name))) return@forEach // already in the list
            val frequency = listOfNotNull(RxText.FREQUENCIES[item.frequency], RxText.TIMINGS[item.timing]).joinToString(" ") { it.get(rx.language) }
            patients.saveChanges(
                RecordTable.MEDICATIONS, patientId, null,
                buildJsonObject {
                    put("name", item.name)
                    put("dose", item.dose)
                    put("frequency", frequency.ifEmpty { null })
                    put("started_on", Dates.today().toString())
                    put("is_current", true)
                    put("notes", listOfNotNull(
                        item.duration?.let { RxText.duration(it, item.durationUnit ?: "days", rx.language) }, item.note,
                    ).joinToString(". ").ifEmpty { null })
                },
            )
        }
    }

    /** Any change makes an earlier preview out of date. */
    private fun edit(change: (RxEditorState) -> RxEditorState) {
        if (_state.value.working) return
        previewed = null
        _state.update { change(it).copy(preview = null, error = null) }
    }

    private fun draft(change: (RxDraft) -> RxDraft) = _state.update { s -> s.copy(draft = s.draft?.let(change)) }
    private fun item(change: (RxItem) -> RxItem) = draft { it.copy(item = change(it.item)) }
}
