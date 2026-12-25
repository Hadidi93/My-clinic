package com.myclinic.app.ui.prescriptions

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.prescription.PrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionSetupRepository
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.data.toDataError
import com.myclinic.app.ui.navigation.PrescriptionRoute
import com.myclinic.domain.prescription.PaperDoc
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.report.MedicalReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class RxViewState(
    val loading: Boolean = true,
    /** A prescription or a report. */
    val rx: PaperDoc? = null,
    val patientName: String = "",
    val pages: List<ImageBitmap> = emptyList(),
    /** I wrote it: only then can it be printed or shared. */
    val mine: Boolean = false,
    val canCancel: Boolean = false,
    val working: Boolean = false,
    val print: ExportedFile? = null,
    val share: ExportedFile? = null,
    val error: DataError? = null,
) {
    val isReport: Boolean get() = rx is MedicalReport
    val canOutput: Boolean get() = mine && rx != null && !rx.isCancelled && pages.isNotEmpty()
}

/** An issued prescription or report: look at it, print it, share it or cancel it. */
class PrescriptionViewModel(
    savedStateHandle: SavedStateHandle,
    private val patients: PatientRepository,
    private val doctors: DoctorRepository,
    private val setups: PrescriptionSetupRepository,
    private val paper: PrescriptionPaper,
) : ViewModel() {
    private val patientId: String = checkNotNull(savedStateHandle.get<String>(PrescriptionRoute::patientId.name))
    private val prescriptionId: String = checkNotNull(savedStateHandle.get<String>(PrescriptionRoute::prescriptionId.name))
    private val _state = MutableStateFlow(RxViewState())
    val state: StateFlow<RxViewState> = _state.asStateFlow()
    private var pdf: ByteArray? = null

    private data class Shown(val rx: PaperDoc?, val patientName: String, val myId: String?, val owner: Boolean)

    init {
        viewModelScope.launch {
            combine(patients.record(patientId), doctors.myProfile) { record, me ->
                val rx = record?.prescriptions?.firstOrNull { it.id == prescriptionId }
                    ?: record?.reports?.firstOrNull { it.id == prescriptionId }
                // The server's time stamps change after the upload: no reason to draw it again.
                Shown(rx?.settled(),
                    record?.patient?.fullName.orEmpty(), me?.id, me != null && record?.patient?.ownerId == me.id)
            }.distinctUntilChanged().collect(::show)
        }
    }

    private suspend fun show(s: Shown) {
        val rx = s.rx
        if (rx == null) {
            _state.update { it.copy(loading = false, rx = null) }
            return
        }
        val mine = s.myId != null && rx.createdBy == s.myId
        _state.update {
            it.copy(rx = rx, patientName = s.patientName, mine = mine, canCancel = !rx.isCancelled && (mine || s.owner))
        }
        try {
            // Signature and logo photo: only the writer has them.
            val setup = if (mine) setups.load().getOrNull() else null
            val bytes = paper.pdf(rx, s.patientName, setup)
            pdf = bytes
            val pages = paper.pages(bytes)
            _state.update { it.copy(loading = false, pages = pages) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = DataError.UNKNOWN) }
        }
    }

    fun print() = output { file -> copy(print = file) }
    fun share() = output { file -> copy(share = file) }
    fun onOutputHandled() = _state.update { it.copy(print = null, share = null) }

    private fun output(set: RxViewState.(ExportedFile) -> RxViewState) {
        val bytes = pdf ?: return
        val s = _state.value
        if (!s.canOutput || s.working) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val file = paper.save(bytes, s.patientName)
                _state.update { it.set(file).copy(working = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = DataError.UNKNOWN) }
            }
        }
    }

    fun cancel(reason: String) {
        val s = _state.value
        if (!s.canCancel || s.working) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                patients.saveChanges(if (s.isReport) RecordTable.MEDICAL_REPORTS else RecordTable.PRESCRIPTIONS, patientId, prescriptionId, buildJsonObject {
                    put("cancelled_at", Dates.nowIso())
                    put("cancel_reason", reason.trim().take(300).ifEmpty { null })
                })
                _state.update { it.copy(working = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = e.toDataError()) }
            }
        }
    }
}
