package com.myclinic.app.ui.fees

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.export.ResearchZipWriter
import com.myclinic.app.data.fees.FeeRepository
import com.myclinic.app.data.fees.NewPayment
import com.myclinic.app.data.prescription.PrescriptionPaper
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.data.secretary.SecretaryRepository
import com.myclinic.app.data.toDataError
import com.myclinic.app.ui.navigation.FeesRoute
import com.myclinic.app.ui.navigation.PatientFeesRoute
import com.myclinic.app.ui.navigation.PaymentRoute
import com.myclinic.app.ui.navigation.ReceiptRoute
import com.myclinic.domain.fees.FeeBalance
import com.myclinic.domain.fees.FeeEntry
import com.myclinic.domain.fees.FeeKind
import com.myclinic.domain.fees.FeeLetterhead
import com.myclinic.domain.fees.FeeMethod
import com.myclinic.domain.fees.FeeSettings
import com.myclinic.domain.fees.FeeTotals
import com.myclinic.domain.fees.Fees
import com.myclinic.domain.fees.PatientFees
import com.myclinic.domain.fees.Receipt
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientQuery
import com.myclinic.domain.record.PatientSearch
import com.myclinic.domain.record.PatientSummaries
import com.myclinic.domain.record.StatusFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

enum class FeesTab { DAY, MONTH, OWED }

data class FeesState(
    /** False: a secretary, who only sees today. */
    val isDoctor: Boolean = false,
    val tab: FeesTab = FeesTab.DAY,
    val day: LocalDate = Fees.today(),
    val loading: Boolean = true,
    val entries: List<FeeEntry> = emptyList(),
    val balances: List<FeeBalance> = emptyList(),
    /** Not null: choosing the patient who pays. */
    val query: String? = null,
    val matches: List<Patient> = emptyList(),
    val working: Boolean = false,
    val share: ExportedFile? = null,
    val error: DataError? = null,
) {
    val totals: FeeTotals get() = Fees.totals(entries)
    fun canCorrect(e: FeeEntry): Boolean = !e.isVoided && (isDoctor || !e.byDoctor)
}

/** A doctor's payments by day or month and who still owes money; for a secretary only today's. */
class FeesViewModel(
    savedStateHandle: SavedStateHandle,
    private val fees: FeeRepository,
    doctors: DoctorRepository,
    private val patients: PatientRepository,
    private val secretaries: SecretaryRepository,
    private val exporter: ResearchZipWriter,
) : ViewModel() {
    val doctorId: String = checkNotNull(savedStateHandle[FeesRoute::doctorId.name])
    private val _state = MutableStateFlow(FeesState(isDoctor = doctors.myProfile.value?.id == doctorId))
    val state: StateFlow<FeesState> = _state.asStateFlow()
    private var loading: Job? = null
    private var search: Job? = null

    fun refresh() {
        loading?.cancel() // only what is shown last counts
        loading = viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val s = _state.value
        val result = if (s.tab == FeesTab.OWED) {
            fees.balances().map { found -> { old: FeesState -> old.copy(balances = found) } }
        } else {
            val (from, to) = range(s)
            fees.entries(doctorId, from, to).map { found -> { old: FeesState -> old.copy(entries = found) } }
        }
        result
            .onSuccess { change -> _state.update { change(it).copy(loading = false, error = null) } }
            // Nothing stays on screen if access has just ended.
            .onFailure { e -> _state.update { it.copy(loading = false, entries = emptyList(), balances = emptyList(), error = e.toDataError()) } }
    }

    private fun range(s: FeesState): Pair<LocalDate, LocalDate> = when {
        !s.isDoctor -> Fees.today() to Fees.today()
        s.tab == FeesTab.MONTH -> Fees.month(s.day)
        else -> s.day to s.day
    }

    private fun show(change: (FeesState) -> FeesState) {
        _state.update { change(it).copy(loading = true, entries = emptyList(), balances = emptyList(), error = null) }
        refresh()
    }

    fun onTab(tab: FeesTab) { if (_state.value.isDoctor) show { it.copy(tab = tab) } }
    fun onDay(day: LocalDate) = show { it.copy(day = day) }
    fun move(steps: Int) = show {
        it.copy(day = it.day.plus(steps, if (it.tab == FeesTab.MONTH) DateTimeUnit.MONTH else DateTimeUnit.DAY))
    }

    fun void(entry: FeeEntry, reason: String) {
        if (_state.value.working) return
        _state.update { it.copy(working = true) }
        viewModelScope.launch {
            val failure = fees.void(doctorId, entry.id, reason).exceptionOrNull()
            load()
            _state.update { it.copy(working = false, error = failure?.toDataError() ?: it.error) }
        }
    }

    fun onQuery(text: String?) {
        search?.cancel()
        _state.update { it.copy(query = text, matches = emptyList(), error = null) }
        if (text == null || text.trim().length < 2) return
        search = viewModelScope.launch {
            if (_state.value.isDoctor) {
                val today = Fees.today()
                val all = patients.records.first().map { PatientSummaries.from(it, today) }
                val found = PatientSearch.filter(all, PatientQuery(text = text, status = StatusFilter.ALL), today).take(20).map { it.patient }
                _state.update { it.copy(matches = found) }
            } else {
                delay(SEARCH_DELAY_MS)
                secretaries.findPatients(doctorId, text)
                    .onSuccess { found -> _state.update { it.copy(matches = found) } }
                    .onFailure { e -> _state.update { it.copy(error = e.toDataError()) } }
            }
        }
    }

    /** The month on screen as a spreadsheet; written to the activity log first. */
    fun export(lang: String, title: String) {
        val s = _state.value
        if (!s.isDoctor || s.tab != FeesTab.MONTH || s.working || s.loading || s.entries.none { !it.isVoided }) return
        val (from, to) = range(s)
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            fees.logExport(from, to)
                .onFailure { e -> _state.update { it.copy(working = false, error = e.toDataError()) } }
                .onSuccess {
                    try {
                        val file = exporter.sheet(Fees.sheet(s.entries, from, to, lang), title)
                        _state.update { it.copy(working = false, share = file) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(working = false, error = DataError.UNKNOWN) }
                    }
                }
        }
    }

    fun onShared() = _state.update { it.copy(share = null) }

    private companion object { const val SEARCH_DELAY_MS = 350L }
}

data class PaymentState(
    val loading: Boolean = true,
    val fees: PatientFees? = null,
    /** The line being corrected. */
    val old: FeeEntry? = null,
    val kind: String = FeeKind.PRICED.first(),
    val price: String = "",
    val discount: String = "",
    val paid: String = "",
    /** Until something is typed, the whole amount is suggested as paid. */
    val paidTyped: Boolean = false,
    val method: String = FeeMethod.CASH,
    val reason: String = "",
    val showErrors: Boolean = false,
    val saving: Boolean = false,
    /** What the server recorded. */
    val saved: FeeEntry? = null,
    val error: DataError? = null,
) {
    val isBalance: Boolean get() = kind == FeeKind.BALANCE
    val mayDiscount: Boolean get() = fees?.freePrices == true
    /** A secretary can't change a price the doctor has set. */
    val priceLocked: Boolean get() = !mayDiscount && fees?.prices?.containsKey(kind) == true

    val priceValue: Int? get() = if (isBalance) 0 else Fees.parse(price)
    val discountValue: Int? get() = if (isBalance || discount.isBlank()) 0 else Fees.parse(discount)
    val paidValue: Int? get() = Fees.parse(paid)
    val due: Int? get() = priceValue?.let { p -> discountValue?.let { d -> (p - d).takeIf { it >= 0 } } }

    /** Owed before this payment, as if the corrected line had never been. */
    val owedBefore: Long get() = (fees?.owed ?: 0) - (old?.effect ?: 0)
    /** Owed once this payment is recorded. */
    val owedAfter: Long? get() = due?.let { d -> paidValue?.let { p -> owedBefore + d - p } }
    val nothing: Boolean get() = priceValue == 0 && paidValue == 0 || (isBalance && paidValue == 0)
    val valid: Boolean get() = due != null && paidValue != null && !nothing

    /** Lines already recorded today, so nobody pays twice by mistake. */
    val alreadyToday: List<FeeEntry> get() = fees?.entries.orEmpty().filter { !it.isVoided && it.paidOn == fees?.today && it.id != old?.id }
}

/** Recording what a patient pays, or correcting a line. For the doctor and their secretary. */
@OptIn(ExperimentalUuidApi::class)
class PaymentViewModel(savedStateHandle: SavedStateHandle, private val repository: FeeRepository) : ViewModel() {
    val doctorId: String = checkNotNull(savedStateHandle[PaymentRoute::doctorId.name])
    val patientId: String = checkNotNull(savedStateHandle[PaymentRoute::patientId.name])
    private val visitType: String? = savedStateHandle[PaymentRoute::visitType.name]
    private val appointmentId: String? = savedStateHandle[PaymentRoute::appointmentId.name]
    private val correctId: String? = savedStateHandle[PaymentRoute::correctId.name]

    // Chosen once, so pressing Save again after a lost connection can't record it twice.
    private val newId = Uuid.random().toString()
    private val _state = MutableStateFlow(PaymentState())
    val state: StateFlow<PaymentState> = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            repository.patient(doctorId, patientId)
                .onSuccess { found ->
                    val old = correctId?.let { id -> found.entries.firstOrNull { it.id == id && !it.isVoided } }
                    if (correctId != null && old == null) { // corrected meanwhile, or no longer theirs
                        _state.update { it.copy(loading = false, error = DataError.NOT_ALLOWED) }
                        return@onSuccess
                    }
                    _state.update {
                        val s = it.copy(loading = false, fees = found, old = old)
                        if (old == null) s.withKind(visitType?.takeIf { v -> v in FeeKind.PRICED } ?: s.kind)
                        else s.withKind(old.kind).copy(paid = old.paid.toString(), paidTyped = true, method = old.method ?: FeeMethod.CASH)
                    }
                }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.toDataError()) } }
        }
    }

    private fun PaymentState.withKind(kind: String): PaymentState {
        val same = old?.takeIf { it.kind == kind }
        return copy(
            kind = kind,
            price = (same?.price ?: fees?.prices?.get(kind))?.toString().orEmpty(),
            discount = same?.discount?.takeIf { it > 0 }?.toString().orEmpty(),
            paidTyped = false,
        ).suggested()
    }

    private fun PaymentState.suggested(): PaymentState = when {
        paidTyped -> this
        isBalance -> copy(paid = owedBefore.takeIf { it > 0 }?.toString().orEmpty())
        else -> copy(paid = due?.toString().orEmpty())
    }

    fun onKind(kind: String) = edit { if (it.kind == kind) it else it.withKind(kind) }
    fun onPrice(v: String) = edit { if (it.priceLocked) it else it.copy(price = v.take(12)).suggested() }
    fun onDiscount(v: String) = edit { if (it.mayDiscount) it.copy(discount = v.take(12)).suggested() else it }
    fun onPaid(v: String) = edit { it.copy(paid = v.take(12), paidTyped = true) }
    fun onMethod(v: String) = edit { it.copy(method = v) }
    fun onReason(v: String) = edit { it.copy(reason = v.take(300)) }

    private fun edit(change: (PaymentState) -> PaymentState) = _state.update { if (it.saving) it else change(it).copy(error = null) }

    fun save() {
        val s = _state.value
        if (s.saving || s.saved != null || s.fees == null) return
        if (!s.valid) {
            _state.update { it.copy(showErrors = true) }
            return
        }
        val paid = s.paidValue!!
        val payment = NewPayment(newId, patientId, s.kind, s.priceValue!!, s.discountValue!!, paid, s.method.takeIf { paid > 0 },
            appointmentId = appointmentId ?: s.old?.appointmentId, replacesId = s.old?.id, reason = s.reason.trim().ifEmpty { null })
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val failure = repository.record(doctorId, payment).exceptionOrNull()
            // Always show what is really recorded: an earlier try may have arrived although its answer got lost.
            val stored = repository.patient(doctorId, patientId).getOrNull()?.entries?.firstOrNull { it.id == newId }
                ?: if (failure == null) FeeEntry(newId, patientId, s.fees.patientName, paidOn = s.old?.paidOn ?: s.fees.today, kind = payment.kind,
                    price = payment.price, discount = payment.discount, paid = paid, method = payment.method) else null
            _state.update { it.copy(saving = false, saved = stored, error = if (stored == null) failure?.toDataError() else null) }
        }
    }
}

data class ReceiptState(
    val loading: Boolean = true,
    val language: String = "ar",
    val pages: List<ImageBitmap> = emptyList(),
    val working: Boolean = false,
    val print: ExportedFile? = null,
    val share: ExportedFile? = null,
    val error: DataError? = null,
)

/** A receipt on the doctor's own paper, to print or send. */
class ReceiptViewModel(savedStateHandle: SavedStateHandle, private val fees: FeeRepository, private val paper: PrescriptionPaper) : ViewModel() {
    private val doctorId: String = checkNotNull(savedStateHandle[ReceiptRoute::doctorId.name])
    private val patientId: String = checkNotNull(savedStateHandle[ReceiptRoute::patientId.name])
    private val entryId: String = checkNotNull(savedStateHandle[ReceiptRoute::entryId.name])
    private val _state = MutableStateFlow(ReceiptState())
    val state: StateFlow<ReceiptState> = _state.asStateFlow()
    private var head: FeeLetterhead? = null
    private var entry: FeeEntry? = null
    private var name = ""
    private var pdf: ByteArray? = null
    private var drawing: Job? = null

    init { load() }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val found = fees.patient(doctorId, patientId)
            val heading = fees.letterhead(doctorId)
            val failure = found.exceptionOrNull() ?: heading.exceptionOrNull()
            // Only for money that was really received.
            entry = found.getOrNull()?.entries?.firstOrNull { it.id == entryId && !it.isVoided && it.paid > 0 }
            if (failure != null || entry == null) {
                _state.update { it.copy(loading = false, error = failure?.toDataError() ?: DataError.NOT_ALLOWED) }
                return@launch
            }
            name = found.getOrThrow().patientName
            head = heading.getOrThrow()
            onLanguage(heading.getOrThrow().ready.language)
        }
    }

    fun onLanguage(language: String) {
        val h = head ?: return
        val e = entry ?: return
        drawing?.cancel()
        pdf = null
        _state.update { it.copy(language = language, loading = true, pages = emptyList(), error = null) }
        drawing = viewModelScope.launch {
            try {
                val bytes = paper.pdf(Receipt(e, language, h.ready), name, PrescriptionSetup(letterhead = h.ready, logoPhoto = h.logoPhoto))
                val pages = paper.pages(bytes)
                pdf = bytes
                _state.update { it.copy(loading = false, pages = pages) }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                _state.update { it.copy(loading = false, error = DataError.UNKNOWN) }
            }
        }
    }

    fun print() = output { copy(print = it) }
    fun share() = output { copy(share = it) }
    fun onOutputHandled() = _state.update { it.copy(print = null, share = null) }

    private fun output(set: ReceiptState.(ExportedFile) -> ReceiptState) {
        val bytes = pdf ?: return
        if (_state.value.working) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val file = paper.save(bytes, name)
                _state.update { it.set(file).copy(working = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = DataError.UNKNOWN) }
            }
        }
    }
}

/** Prices being typed, one per visit kind; empty = no price set. */
data class PriceForm(val texts: Map<String, String> = emptyMap(), val showErrors: Boolean = false, val saving: Boolean = false, val saved: Boolean = false) {
    fun wrong(kind: String): Boolean = texts[kind].orEmpty().let { it.isNotBlank() && Fees.parse(it) == null }
    val valid: Boolean get() = texts.keys.none(::wrong)
    val prices: Map<String, Int> get() = FeeKind.PRICED.mapNotNull { k -> Fees.parse(texts[k].orEmpty())?.let { k to it } }.toMap()
    fun with(kind: String, text: String) = copy(texts = texts + (kind to text.take(12)), saved = false)

    companion object { fun of(prices: Map<String, Int>) = PriceForm(prices.mapValues { it.value.toString() }) }
}

data class FeeSettingsState(
    val loading: Boolean = true,
    val loaded: Boolean = false,
    val form: PriceForm = PriceForm(),
    val secretaryDiscounts: Boolean = false,
    val error: DataError? = null,
)

/** The doctor's usual prices, and whether secretaries may change them for a visit. */
class FeeSettingsViewModel(private val fees: FeeRepository) : ViewModel() {
    private val _state = MutableStateFlow(FeeSettingsState())
    val state: StateFlow<FeeSettingsState> = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            fees.settings()
                .onSuccess { s -> _state.update { it.copy(loading = false, loaded = true, form = PriceForm.of(s.prices), secretaryDiscounts = s.secretaryDiscounts) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.toDataError()) } }
        }
    }

    fun onPrice(kind: String, text: String) = _state.update { it.copy(form = it.form.with(kind, text), error = null) }
    fun onSecretaryDiscounts(on: Boolean) = _state.update { it.copy(secretaryDiscounts = on, form = it.form.copy(saved = false)) }

    fun save() {
        val s = _state.value
        if (!s.loaded || s.form.saving) return
        if (!s.form.valid) {
            _state.update { it.copy(form = it.form.copy(showErrors = true)) }
            return
        }
        _state.update { it.copy(form = it.form.copy(saving = true), error = null) }
        viewModelScope.launch {
            val failure = fees.saveSettings(FeeSettings(s.form.prices, s.secretaryDiscounts)).exceptionOrNull()
            _state.update { it.copy(form = it.form.copy(saving = false, saved = failure == null), error = failure?.toDataError()) }
        }
    }
}

data class PatientFeesState(
    val loading: Boolean = true,
    val fees: PatientFees? = null,
    val form: PriceForm = PriceForm(),
    val working: Boolean = false,
    val error: DataError? = null,
)

/** One patient's payments with this doctor, and their own prices. */
class PatientFeesViewModel(savedStateHandle: SavedStateHandle, private val repository: FeeRepository) : ViewModel() {
    val doctorId: String = checkNotNull(savedStateHandle[PatientFeesRoute::doctorId.name])
    val patientId: String = checkNotNull(savedStateHandle[PatientFeesRoute::patientId.name])
    private val _state = MutableStateFlow(PatientFeesState())
    val state: StateFlow<PatientFeesState> = _state.asStateFlow()

    fun refresh() { viewModelScope.launch { load() } }

    private suspend fun load() {
        repository.patient(doctorId, patientId)
            .onSuccess { found ->
                _state.update {
                    // Prices being typed are kept.
                    val form = if (it.fees == null || it.form.saved) PriceForm.of(found.specialPrices).copy(saved = it.form.saved) else it.form
                    it.copy(loading = false, fees = found, form = form, error = null)
                }
            }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.toDataError()) } }
    }

    fun void(entry: FeeEntry, reason: String) {
        if (_state.value.working) return
        _state.update { it.copy(working = true) }
        viewModelScope.launch {
            val failure = repository.void(doctorId, entry.id, reason).exceptionOrNull()
            load()
            _state.update { it.copy(working = false, error = failure?.toDataError() ?: it.error) }
        }
    }

    fun onPrice(kind: String, text: String) = _state.update { it.copy(form = it.form.with(kind, text), error = null) }

    fun savePrices() {
        val f = _state.value.form
        if (f.saving || _state.value.fees == null) return
        if (!f.valid) {
            _state.update { it.copy(form = f.copy(showErrors = true)) }
            return
        }
        _state.update { it.copy(form = f.copy(saving = true), error = null) }
        viewModelScope.launch {
            val failure = repository.savePatientPrices(patientId, f.prices).exceptionOrNull()
            _state.update { it.copy(form = it.form.copy(saving = false, saved = failure == null), error = failure?.toDataError()) }
        }
    }
}
