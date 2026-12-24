package com.myclinic.app.ui.patients

import com.myclinic.shared.resources.*
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.audit.AuditRepository
import com.myclinic.app.data.export.ExportPaper
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.export.RecordPdfWriter
import com.myclinic.app.ui.files.FileRenderer
import com.myclinic.domain.forms.Vocabulary
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.getString
import com.myclinic.domain.record.ExportLabels
import com.myclinic.domain.record.RecordExport
import com.myclinic.app.data.consults.ConsultRepository
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.toDataError
import com.myclinic.domain.consult.ReferralRules
import kotlinx.coroutines.flow.asStateFlow
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.ui.navigation.PatientDetailRoute
import com.myclinic.domain.model.PatientRef
import com.myclinic.domain.permissions.AccessPolicy
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.TimelineBuilder
import com.myclinic.domain.record.TimelineEvent
import com.myclinic.domain.record.LabTrends
import com.myclinic.domain.record.VitalsSeries
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.myclinic.domain.record.RecordTable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class PatientDetailUiState(
    val loading: Boolean = true,
    val record: PatientRecord? = null,
    val ageYears: Int? = null,
    /** Primary doctor: may delete/restore (co-managers may only edit entries). */
    val isOwner: Boolean = false,
    val timeline: List<TimelineEvent> = emptyList(),
    /** Vital signs and lab tests that have values, for the trends tab. */
    val trends: List<Trend> = emptyList(),
    val selectedTrend: Trend? = null,
)

/** Why the written papers couldn't be added to the PDF. Nothing is exported then, rather than leaving one out silently. */
enum class PapersProblem { NOT_LOADED, TOO_MANY }

/** Making a PDF of the record: [share] is the share sheet to open once ready. */
data class ExportState(
    val working: Boolean = false,
    val share: ExportedFile? = null,
    val error: DataError? = null,
    val papersProblem: PapersProblem? = null,
)

/** Ending co-management from the record (co-manager side). */
data class EndComanagementState(val working: Boolean = false, val ended: Boolean = false, val error: DataError? = null)

class PatientDetailViewModel(
    savedStateHandle: SavedStateHandle,
    private val repository: PatientRepository,
    private val doctorRepository: DoctorRepository,
    private val consults: ConsultRepository,
    private val audit: AuditRepository,
    private val pdf: RecordPdfWriter,
    private val renderer: FileRenderer,
) : ViewModel() {

    private val _exportState = MutableStateFlow(ExportState())
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    /**
     * Exports the record as a PDF in [language]. The export is written to the
     * audit log first; if that fails (e.g. offline), nothing is exported.
     * [withDocuments] adds the written papers as extra pages at the end.
     */
    fun export(language: String, withDocuments: Boolean = false) {
        val record = state.value.record ?: return
        _exportState.value = ExportState(working = true)
        viewModelScope.launch {
            val papers = if (withDocuments) {
                loadPapers(record, language) ?: return@launch
            } else {
                emptyList()
            }
            audit.logExport(patientId).onFailure { e ->
                _exportState.value = ExportState(error = e.toDataError())
                return@launch
            }
            runCatching {
                // Texts with numbers are filled in here (the shared texts are read ahead, outside the PDF code).
                val ageText = getString(Res.string.age_years_short)
                val checklistText = getString(Res.string.checklist_progress)
                val doc = RecordExport.build(
                    record, language, Dates.today(), ::formatDate, ::formatDateTime,
                    ExportLabels(
                        ageYears = { ageText.replace("%1\$d", it.toString()) },
                        noKnownAllergies = getString(Res.string.export_no_allergies),
                        current = getString(Res.string.current),
                        stopped = getString(Res.string.stopped),
                        investigations = getString(Res.string.section_investigations),
                        checklist = { done, total ->
                            checklistText.replace("%1\$d", done.toString()).replace("%2\$d", total.toString())
                        },
                    ),
                )
                pdf.write(doc, doctorRepository.myProfile.value?.fullName.orEmpty(), record.patient.fullName, papers)
            }
                .onSuccess { _exportState.value = ExportState(share = it) }
                .onFailure { _exportState.value = ExportState(error = DataError.UNKNOWN) }
        }
    }

    /** All papers as pictures, or null (and the reason in the state) if one can't be loaded or there are too many pages. */
    private suspend fun loadPapers(record: PatientRecord, language: String): List<ExportPaper>? {
        val papers = mutableListOf<ExportPaper>()
        var pages = 0
        for (d in record.documents) {
            val rendered = try {
                val bytes = repository.loadFile(d.storagePath)
                if (d.isPdf) renderer.pdfPages(bytes, PAPER_WIDTH_PX, MAX_PAPER_PAGES) else listOf(renderer.image(bytes, PAPER_PHOTO_PX)) to false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _exportState.value = ExportState(papersProblem = PapersProblem.NOT_LOADED)
                return null
            }
            pages += rendered.first.size
            if (rendered.second || pages > MAX_PAPER_PAGES) {
                _exportState.value = ExportState(papersProblem = PapersProblem.TOO_MANY)
                return null
            }
            val caption = listOfNotNull(
                d.docType?.let { Vocabulary.option(it).get(language) }, formatDate(d.docDate), d.caption?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            papers += ExportPaper(caption, rendered.first)
        }
        return papers
    }

    fun onExportHandled() {
        _exportState.value = ExportState()
    }

    private val _endState = MutableStateFlow(EndComanagementState())
    val endState: StateFlow<EndComanagementState> = _endState.asStateFlow()

    fun clearEndError() {
        _endState.value = _endState.value.copy(error = null)
    }

    /** Ends my co-management of this patient; the record then leaves this phone with the next sync. */
    fun endComanagement() {
        _endState.value = EndComanagementState(working = true)
        viewModelScope.launch {
            val referral = consults.myReferrals().getOrElse { e ->
                _endState.value = EndComanagementState(error = e.toDataError())
                return@launch
            }.firstOrNull { it.patientId == patientId && it.received && ReferralRules.canEnd(it) }
            if (referral == null) {
                _endState.value = EndComanagementState(error = DataError.NOT_ALLOWED)
                return@launch
            }
            consults.endReferral(referral.id)
                .onSuccess {
                    repository.startSync()
                    _endState.value = EndComanagementState(ended = true)
                }
                .onFailure { e -> _endState.value = EndComanagementState(error = e.toDataError()) }
        }
    }

    val patientId: String = checkNotNull(savedStateHandle.get<String>(PatientDetailRoute::patientId.name))
    private val selectedTrend = MutableStateFlow<Trend?>(null)

    val state: StateFlow<PatientDetailUiState> = combine(
        repository.record(patientId),
        doctorRepository.myProfile,
        selectedTrend,
    ) { record, me, selected ->
        if (record == null) return@combine PatientDetailUiState(loading = false)
        val trends = VitalsSeries.available(record.examinations).map { Trend.Vital(it) } +
            LabTrends.available(record.investigationResults).map { Trend.Lab(it) }
        PatientDetailUiState(
            loading = false,
            record = record,
            ageYears = Dates.age(record.patient.dateOfBirth, record.patient.ageYears, Dates.today()),
            isOwner = me != null && AccessPolicy.canManagePatient(
                me.id, PatientRef(record.patient.id, record.patient.ownerId, record.patient.isDeleted),
            ),
            timeline = TimelineBuilder.build(record),
            trends = trends,
            selectedTrend = selected?.takeIf { it in trends } ?: trends.firstOrNull(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PatientDetailUiState())

    init {
        repository.logView(patientId) // audit: who opened which record, and when
    }

    fun selectTrend(trend: Trend) {
        selectedTrend.value = trend
    }

    fun setDeleted(deleted: Boolean) {
        viewModelScope.launch { repository.setPatientDeleted(patientId, deleted) }
    }

    /** "Discharged / follow-up finished": leaves the main list, stays complete and searchable. */
    fun setDischarged(discharged: Boolean) {
        viewModelScope.launch {
            repository.saveChanges(
                RecordTable.PATIENTS, patientId, patientId,
                JsonObject(mapOf("discharged_at" to if (discharged) JsonPrimitive(Dates.nowIso()) else JsonNull)),
            )
        }
    }

    companion object {
        /** More pages than this could run out of memory and make a PDF too big to send. */
        const val MAX_PAPER_PAGES = 30
        private const val PAPER_WIDTH_PX = 1240
        private const val PAPER_PHOTO_PX = 1600
    }
}
