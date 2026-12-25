package com.myclinic.app.ui.prescriptions

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.prescription.PdfPrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionSetupRepository
import com.myclinic.app.data.toDataError
import com.myclinic.domain.forms.Vocabulary
import com.myclinic.domain.model.Doctor
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxText
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.record.Dates
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RxSetupState(
    val loading: Boolean = true,
    /** What is on the screen; stored with [PrescriptionSetupViewModel.save]. Null if it couldn't be loaded. */
    val setup: PrescriptionSetup? = null,
    /** How the chosen signature will look on the paper. */
    val signature: ImageBitmap? = null,
    val signatureFailed: Boolean = false,
    val showErrors: Boolean = false,
    val working: Boolean = false,
    val saved: Boolean = false,
    /** Something typed or chosen here is not stored yet. */
    val unsaved: Boolean = false,
    val sample: List<ImageBitmap>? = null,
    val error: DataError? = null,
)

/** My prescription paper: heading, style, logo, signature, templates and medicine list. */
class PrescriptionSetupViewModel(
    private val setups: PrescriptionSetupRepository,
    private val doctors: DoctorRepository,
    private val paper: PrescriptionPaper,
) : ViewModel() {
    private val _state = MutableStateFlow(RxSetupState())
    val state: StateFlow<RxSetupState> = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            setups.load()
                .onSuccess { s ->
                    val filled = if (s.letterhead.isReady) s else s.copy(letterhead = fromProfile(s.letterhead, doctors.myProfile.value))
                    _state.update { it.copy(loading = false, setup = filled) }
                    refreshSignature()
                }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.toDataError()) } }
        }
    }

    /** A first version from the profile. The profile's phone is left out: it may be a private number. */
    private fun fromProfile(head: Letterhead, me: Doctor?): Letterhead {
        if (me == null) return head
        val arabic = me.fullName.any { it in 'ء'..'ي' }
        val grade = me.grade?.let { Vocabulary.option(it) }
        return if (arabic) {
            head.copy(nameAr = me.fullName, titleAr = listOfNotNull(grade?.ar, me.specialty).joinToString(" "), workplaceAr = me.hospital.orEmpty())
        } else {
            head.copy(nameEn = me.fullName, titleEn = listOfNotNull(grade?.en, me.specialty).joinToString(", "), workplaceEn = me.hospital.orEmpty())
        }
    }

    fun onHead(change: (Letterhead) -> Letterhead) {
        val before = _state.value.setup?.letterhead?.signature
        edit { it.copy(letterhead = change(it.letterhead)) }
        if (before != _state.value.setup?.letterhead?.signature) refreshSignature()
    }

    fun onLogoPicked(read: suspend () -> ByteArray) = readPicture(read) { s, picture -> s.copy(logoPhoto = picture) }

    fun onDrawn(strokes: List<List<Float>>) {
        edit { it.copy(signatureDrawing = strokes) }
        refreshSignature()
    }

    fun onSignaturePicked(read: suspend () -> ByteArray) {
        viewModelScope.launch {
            try {
                val candidate = PrescriptionSetup(signaturePhoto = PdfPrescriptionPaper.encode(read()))
                if (paper.signature(candidate, SignatureFormat.PHOTO) == null) {
                    _state.update { it.copy(signatureFailed = true) } // keep the earlier one
                    return@launch
                }
                edit { it.copy(signaturePhoto = candidate.signaturePhoto) }
                refreshSignature()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.toDataError()) }
            }
        }
    }

    /** Deleted at once, not only after "Save". */
    fun removeSignature() {
        storeNow { it.copy(signatureDrawing = emptyList(), signaturePhoto = null, letterhead = it.letterhead.copy(signature = SignatureFormat.BLANK)) }
        refreshSignature()
    }

    fun deleteTemplate(id: String) = storeNow { s -> s.copy(templates = s.templates.filterNot { it.id == id }) }
    fun deleteReportTemplate(id: String) = storeNow { s -> s.copy(reportTemplates = s.reportTemplates.filterNot { it.id == id }) }
    fun deleteHospital(name: String) = storeNow { s -> s.copy(hospitals = s.hospitals - name) }
    fun deleteMedicine(name: String) = storeNow { s -> s.copy(medicines = s.medicines.filterNot { it.name == name }) }

    /** Lists are stored at once, without the unsaved heading typed on the screen. */
    private fun storeNow(change: (PrescriptionSetup) -> PrescriptionSetup) {
        val unsaved = _state.value.unsaved
        edit(change)
        _state.update { it.copy(unsaved = unsaved) }
        viewModelScope.launch {
            setups.save(change).onFailure { e -> _state.update { it.copy(error = e.toDataError()) } }
        }
    }

    fun save() {
        val setup = _state.value.setup ?: return
        if (_state.value.working) return
        if (!setup.letterhead.isReady) {
            _state.update { it.copy(showErrors = true) }
            return
        }
        // A chosen format without a signature would print an empty line without a word: say it here instead.
        if (setup.letterhead.signature != SignatureFormat.BLANK && !setup.canSign) {
            _state.update { it.copy(showErrors = true) }
            return
        }
        val head = setup.letterhead.let { it.copy(phone = it.phone.normalizeDigits(), hours = it.hours.normalizeDigits(), address = it.address.normalizeDigits()) }
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            setups.save {
                it.copy(letterhead = head, signatureDrawing = setup.signatureDrawing, signaturePhoto = setup.signaturePhoto, logoPhoto = setup.logoPhoto)
            }
                .onSuccess { stored -> _state.update { it.copy(working = false, saved = true, unsaved = false, showErrors = false, setup = stored) } }
                .onFailure { e -> _state.update { it.copy(working = false, error = e.toDataError()) } }
        }
    }

    /** Shows the paper with made-up content. */
    fun sample() {
        val setup = _state.value.setup ?: return
        if (_state.value.working) return
        val ar = setup.letterhead.language == "ar"
        val items = listOf(
            RxItem("Demo medicine A", frequency = "twice_daily", timing = "after_food"),
            RxItem("Demo medicine B", frequency = "once_daily", timing = "bedtime"),
        ).map { it.copy(instructions = RxText.instructions(it, setup.letterhead.language)) }
        val rx = Prescription(
            id = "sample", patientId = "sample", issuedAt = Dates.nowIso(), language = setup.letterhead.language, patientAge = 45,
            diagnosis = (if (ar) "تشخيص تجريبي" else "Demo diagnosis").takeIf { setup.letterhead.showDiagnosis },
            items = items, letterhead = setup.letterhead, signed = setup.canSign,
        )
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val pages = paper.pages(paper.pdf(rx, if (ar) "مريض تجريبي" else "Demo Patient", setup))
                _state.update { it.copy(working = false, sample = pages) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = DataError.UNKNOWN) }
            }
        }
    }

    fun closeSample() = _state.update { it.copy(sample = null) }

    private fun readPicture(read: suspend () -> ByteArray, set: (PrescriptionSetup, String) -> PrescriptionSetup) {
        viewModelScope.launch {
            try {
                val picture = PdfPrescriptionPaper.encode(read())
                edit { set(it, picture) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.toDataError()) }
            }
        }
    }

    private fun refreshSignature() {
        viewModelScope.launch {
            val setup = _state.value.setup ?: return@launch
            val picture = paper.signature(setup, setup.letterhead.signature)
            _state.update { it.copy(signature = picture, signatureFailed = false) }
        }
    }

    private fun edit(change: (PrescriptionSetup) -> PrescriptionSetup) =
        _state.update { s -> s.copy(setup = s.setup?.let(change), saved = false, unsaved = true, error = null) }
}
