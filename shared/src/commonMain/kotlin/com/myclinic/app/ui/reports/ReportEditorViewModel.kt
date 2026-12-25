package com.myclinic.app.ui.reports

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
import com.myclinic.app.ui.navigation.NewReportRoute
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.prescription.AllergyCheck
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.HospitalAdmission
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.PatientSearch
import com.myclinic.domain.record.RecordJson
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.record.SurgicalCase
import com.myclinic.domain.report.MedicalReport
import com.myclinic.domain.report.ReportField
import com.myclinic.domain.report.ReportKind
import com.myclinic.domain.report.ReportTemplate
import com.myclinic.domain.report.Reports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid

data class ReportEditorState(
    val loading: Boolean = true,
    val record: PatientRecord? = null,
    val doctorName: String = "",
    val verified: Boolean = false,
    val setup: PrescriptionSetup? = null,
    val setupError: DataError? = null,
    /** The issued report being corrected. */
    val replaces: MedicalReport? = null,
    val kind: String = ReportKind.OPERATION,
    /** Operation reports are always in English. */
    val summaryLanguage: String = "ar",
    val caseId: String? = null,
    val stayId: String? = null,
    val values: Map<String, String> = emptyMap(),
    /** What was filled in from the record. */
    val start: Map<String, String> = emptyMap(),
    val missing: Set<String> = emptySet(),
    val printSignature: Boolean = false,
    val fromTemplate: Boolean = false,
    val templateNameTaken: Boolean = false,
    val templateSaved: Boolean = false,
    val askAllergy: Boolean = false,
    val working: Boolean = false,
    val preview: List<ImageBitmap>? = null,
    val error: DataError? = null,
    val issuedId: String? = null,
) {
    val language: String get() = if (kind == ReportKind.OPERATION) "en" else summaryLanguage
    val case: SurgicalCase? get() = record?.surgicalCases?.firstOrNull { it.id == caseId }
    val stay: HospitalAdmission? get() = record?.admissions?.firstOrNull { it.id == stayId }
    val ready: Boolean get() = setup?.letterhead?.isReady == true
    val canWrite: Boolean get() = verified && ready && record != null && !record.patient.isDeleted

    /** Something was typed that isn't in the record. */
    val typed: Boolean get() = (values.keys + start.keys).any { values[it].orEmpty() != start[it].orEmpty() }
    val templates: List<ReportTemplate>
        get() = setup?.reportTemplates.orEmpty().filter { it.kind == kind && it.language == language }
    val lastPrescription: Prescription? get() = record?.prescriptions?.firstOrNull { !it.isCancelled }
    val takesMedicines: Boolean get() = record?.medications.orEmpty().any { it.isCurrent }

    /** Recorded allergies that match a medicine in the summary (only the names before ":" are compared). */
    val allergyMatches: List<Allergy>
        get() = if (kind != ReportKind.DISCHARGE) emptyList() else values["medicines"].orEmpty().lines()
            .flatMap { AllergyCheck.matches(it.substringBefore(':'), record?.allergies.orEmpty()) }.distinct()
}

/** Writing an operation report or a discharge summary. Nothing is stored until "Issue"; after that it is locked. */
class ReportEditorViewModel(
    savedStateHandle: SavedStateHandle,
    private val patients: PatientRepository,
    private val doctors: DoctorRepository,
    private val setups: PrescriptionSetupRepository,
    private val paper: PrescriptionPaper,
) : ViewModel() {
    private val patientId: String = checkNotNull(savedStateHandle.get<String>(NewReportRoute::patientId.name))
    private val replacesId: String? = savedStateHandle[NewReportRoute::replacesId.name]
    private val _state = MutableStateFlow(ReportEditorState())
    val state: StateFlow<ReportEditorState> = _state.asStateFlow()
    private var previewed: MedicalReport? = null
    private var signatureSet = false

    init {
        viewModelScope.launch {
            combine(patients.record(patientId), doctors.myProfile) { record, me -> record to me }.collect { (record, me) ->
                _state.update { old ->
                    val s = old.copy(
                        record = record, loading = false, doctorName = me?.fullName.orEmpty(),
                        verified = me?.verificationStatus == VerificationStatus.VERIFIED,
                    )
                    // Choices are made once: a sync in the background must not change what is being written.
                    if (old.record == null && record != null) s.opened(record) else if (old.doctorName != s.doctorName) s.restarted() else s
                }
            }
        }
    }

    private fun ReportEditorState.opened(record: PatientRecord): ReportEditorState {
        val old = replacesId?.let { id -> record.reports.firstOrNull { it.id == id } }
        if (old != null) {
            val text = old.content.associate { it.key to it.text }
            return copy(replaces = old, kind = old.kind, summaryLanguage = old.language, caseId = old.surgicalCaseId, stayId = old.admissionId,
                start = text, values = text)
        }
        val case = Reports.defaultCase(record)
        val reported = case == null || record.reports.any { it.kind == ReportKind.OPERATION && it.surgicalCaseId == case.id && !it.isCancelled }
        return withKind(if (reported) ReportKind.DISCHARGE else ReportKind.OPERATION)
    }

    private fun ReportEditorState.withKind(kind: String): ReportEditorState {
        val record = record ?: return this
        val case: SurgicalCase?
        val stay: HospitalAdmission?
        if (kind == ReportKind.OPERATION) {
            case = Reports.defaultCase(record)
            stay = case?.let { Reports.stayOf(record, it) }
        } else {
            stay = record.admissions.firstOrNull()
            case = if (stay != null) Reports.caseOf(record, stay) else Reports.defaultCase(record)
        }
        return copy(kind = kind, caseId = case?.id, stayId = stay?.id).emptied()
    }

    /** Starts again: another operation or stay must not keep anything written about the first one. */
    private fun ReportEditorState.emptied() = copy(values = emptyMap(), start = emptyMap(), missing = emptySet(), fromTemplate = false).restarted()

    /** Brings the texts from the record up to date, keeping what was typed. */
    private fun ReportEditorState.restarted(): ReportEditorState {
        val record = record ?: return this
        if (replaces != null) return this
        val name = setup?.letterhead?.nameEn?.takeIf { it.isNotBlank() } ?: doctorName
        val fresh = if (kind == ReportKind.OPERATION) Reports.operationStart(record, case, stay, name)
        else Reports.dischargeStart(record, case, stay, language)
        return copy(start = fresh, values = Reports.refill(values, start, fresh))
    }

    /** Called whenever the screen is shown, also when coming back from setting up the paper. */
    fun refreshSetup() {
        viewModelScope.launch {
            setups.load()
                .onSuccess { setup ->
                    val first = !signatureSet
                    if (setup.letterhead.isReady) signatureSet = true
                    _state.update {
                        it.copy(setup = setup, setupError = null, printSignature = if (first) setup.canSign else it.printSignature && setup.canSign)
                            .restarted()
                    }
                }
                .onFailure { e -> _state.update { it.copy(setupError = if (it.setup == null) e.toDataError() else null) } }
        }
    }

    // ---- choices
    fun onKind(kind: String) = edit { if (it.replaces != null || it.kind == kind) it else it.withKind(kind) }
    fun onLanguage(language: String) = edit { it.copy(summaryLanguage = language).restarted() }

    fun onCase(id: String) = edit { s ->
        val record = s.record
        if (record == null || s.replaces != null || s.caseId == id) return@edit s
        val case = record.surgicalCases.firstOrNull { it.id == id }
        s.copy(caseId = id, stayId = case?.let { Reports.stayOf(record, it) }?.id).emptied()
    }

    fun onStay(id: String) = edit { s ->
        val record = s.record
        if (record == null || s.replaces != null || s.stayId == id) return@edit s
        s.copy(stayId = id, caseId = record.admissions.firstOrNull { it.id == id }?.let { Reports.caseOf(record, it) }?.id).emptied()
    }

    // ---- text
    fun onValue(key: String, text: String) = edit { s ->
        val max = Reports.field(s.kind, key)?.type?.maxLength ?: return@edit s
        s.copy(values = s.values + (key to text.take(max)), missing = s.missing - key)
    }

    private fun addTo(key: String, text: String) = onValue(key, listOf(_state.value.values[key].orEmpty().trim(), text).filter { it.isNotEmpty() }.joinToString("\n"))

    fun addLastPrescription() = _state.value.let { s -> s.lastPrescription?.let { addTo("medicines", Reports.medicinesText(it, s.language)) } }
    fun addCurrentMedicines() = addTo("medicines", Reports.medicinesText(_state.value.record?.medications.orEmpty()))
    fun addCommonWarnings() = addTo("warning_signs", Reports.commonWarningSigns(_state.value.language))
    fun onPrintSignature(v: Boolean) = edit { it.copy(printSignature = v && it.setup?.canSign == true) }

    // ---- templates
    fun useTemplate(t: ReportTemplate) = edit { it.copy(values = Reports.apply(t, it.values), fromTemplate = true) }

    fun saveTemplate(name: String) {
        val s = _state.value
        val title = name.trim().take(80)
        val fields = Reports.templateFields(s.kind, s.values)
        if (title.isEmpty() || fields.isEmpty()) return
        if (s.templates.any { PatientSearch.normalize(it.name) == PatientSearch.normalize(title) }) {
            _state.update { it.copy(templateNameTaken = true) }
            return
        }
        val template = ReportTemplate(Uuid.random().toString(), title, s.kind, s.language, fields)
        viewModelScope.launch {
            setups.save { it.copy(reportTemplates = (listOf(template) + it.reportTemplates).take(Reports.MAX_TEMPLATES)) }
                .onSuccess { saved -> _state.update { it.copy(setup = saved, templateNameTaken = false, templateSaved = true) } }
                .onFailure { e -> _state.update { it.copy(error = e.toDataError()) } }
        }
    }

    fun clearTemplateMessages() = _state.update { it.copy(templateNameTaken = false, templateSaved = false) }

    // ---- finishing
    /** With a medicine that matches a recorded allergy, only after [allergyConfirmed]. */
    fun preview(allergyConfirmed: Boolean = false) {
        val s = _state.value
        val setup = s.setup ?: return
        val record = s.record ?: return
        if (!s.canWrite || s.working) return
        val missing = Reports.missing(s.kind, s.values)
        if (missing.isNotEmpty() || (!allergyConfirmed && s.allergyMatches.isNotEmpty())) {
            _state.update { it.copy(missing = missing, askAllergy = missing.isEmpty()) }
            return
        }
        val report = MedicalReport(
            id = Uuid.random().toString(), patientId = patientId, kind = s.kind, issuedAt = Dates.nowIso(), language = s.language,
            patientAge = Dates.age(record.patient.dateOfBirth, record.patient.ageYears, Dates.today()),
            surgicalCaseId = s.caseId, admissionId = s.stayId, replacesId = s.replaces?.id,
            content = Reports.content(s.kind, s.values), letterhead = setup.letterhead, signed = s.printSignature && setup.canSign,
        )
        _state.update { it.copy(working = true, askAllergy = false, error = null) }
        viewModelScope.launch {
            try {
                val pages = paper.pages(paper.pdf(report, record.patient.fullName, setup))
                previewed = report
                _state.update { it.copy(working = false, preview = pages) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = DataError.UNKNOWN) }
            }
        }
    }

    fun dismissAllergyQuestion() = _state.update { it.copy(askAllergy = false) }

    fun closePreview() {
        previewed = null
        _state.update { it.copy(preview = null) }
    }

    /** Saves exactly what was previewed, then cancels the report it replaces. */
    fun issue() {
        val s = _state.value
        val report = previewed ?: return
        if (!s.canWrite || s.working || s.issuedId != null) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                patients.saveChanges(RecordTable.MEDICAL_REPORTS, patientId, report.id, buildJsonObject {
                    put("kind", report.kind)
                    put("issued_at", Dates.nowIso())
                    put("language", report.language)
                    put("patient_age", report.patientAge)
                    put("surgical_case_id", report.surgicalCaseId)
                    put("admission_id", report.admissionId)
                    put("replaces_id", report.replacesId)
                    put("content", RecordJson.encodeToJsonElement(ListSerializer(ReportField.serializer()), report.content))
                    put("letterhead", RecordJson.encodeToJsonElement(Letterhead.serializer(), report.letterhead))
                    put("signed", report.signed)
                })
                s.replaces?.takeIf { !it.isCancelled }?.let { old ->
                    patients.saveChanges(RecordTable.MEDICAL_REPORTS, patientId, old.id, buildJsonObject {
                        put("cancelled_at", Dates.nowIso())
                        put("cancel_reason", if (old.language == "ar") "استُبدل بتقرير مصحح" else "Replaced by a corrected report")
                    })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = e.toDataError()) }
                return@launch
            }
            report.content.firstOrNull { it.key == "hospital" }?.let { h -> setups.save { it.rememberHospital(h.text) } }
            _state.update { it.copy(working = false, issuedId = report.id) }
        }
    }

    /** Any change makes an earlier preview out of date. */
    private fun edit(change: (ReportEditorState) -> ReportEditorState) {
        if (_state.value.working) return
        previewed = null
        _state.update { change(it).copy(preview = null, error = null) }
    }
}
