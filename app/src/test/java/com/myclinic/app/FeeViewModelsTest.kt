package com.myclinic.app

import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.export.ResearchZipWriter
import com.myclinic.app.data.fees.FeeRepository
import com.myclinic.app.data.fees.NewPayment
import com.myclinic.app.ui.fees.FeesTab
import com.myclinic.app.ui.fees.FeesViewModel
import com.myclinic.app.ui.fees.PaymentViewModel
import com.myclinic.app.ui.fees.ReceiptViewModel
import com.myclinic.domain.fees.FeeBalance
import com.myclinic.domain.fees.FeeEntry
import com.myclinic.domain.fees.FeeKind
import com.myclinic.domain.fees.FeeLetterhead
import com.myclinic.domain.fees.FeeSettings
import com.myclinic.domain.fees.Fees
import com.myclinic.domain.fees.PatientFees
import com.myclinic.domain.fees.Receipt
import com.myclinic.domain.record.CsvFile
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

private class FakeFees : FeeRepository {
    var fees = PatientFees("Demo Patient", "2026-01-02", mapOf("new" to 300, "follow_up" to 0), freePrices = true)
    val recorded = mutableListOf<NewPayment>()
    val ranges = mutableListOf<Pair<LocalDate, LocalDate>>()
    var list = emptyList<FeeEntry>()
    var loseAnswer = false
    var logged = 0
    var offline = false

    override suspend fun patient(doctorId: String, patientId: String) = if (offline) Result.failure(IOException()) else Result.success(fees)
    override suspend fun record(doctorId: String, payment: NewPayment): Result<Unit> {
        if (offline) return Result.failure(IOException())
        recorded += payment
        fees = fees.copy(entries = listOf(FeeEntry(payment.id, payment.patientId, paidOn = fees.today, kind = payment.kind, price = payment.price,
            discount = payment.discount, paid = payment.paid, method = payment.method)) + fees.entries)
        return if (loseAnswer) Result.failure(IOException()) else Result.success(Unit)
    }
    override suspend fun void(doctorId: String, id: String, reason: String) = Result.success(Unit)
    override suspend fun entries(doctorId: String, from: LocalDate, to: LocalDate): Result<List<FeeEntry>> {
        ranges += from to to
        return Result.success(list)
    }
    override suspend fun letterhead(doctorId: String) = Result.success(FeeLetterhead("Dr Demo"))
    override suspend fun balances() = Result.success(listOf(FeeBalance("p1", "Demo Patient", 150)))
    override suspend fun settings() = Result.success(FeeSettings())
    override suspend fun saveSettings(settings: FeeSettings) = Result.success(Unit)
    override suspend fun savePatientPrices(patientId: String, prices: Map<String, Int>) = Result.success(Unit)
    override suspend fun logExport(from: LocalDate, to: LocalDate): Result<Unit> {
        if (offline) return Result.failure(IOException())
        logged++
        return Result.success(Unit)
    }
}

private class FakeSheets : ResearchZipWriter {
    val sheets = mutableListOf<CsvFile>()
    override suspend fun write(files: List<CsvFile>, today: LocalDate, title: String) = ExportedFile("/z", "application/zip", title)
    override suspend fun sheet(file: CsvFile, title: String): ExportedFile {
        sheets += file
        return ExportedFile("/demo.csv", "text/csv", title)
    }
}

/** Recording and listing payments. Made-up amounts only. */
class FeeViewModelsTest {
    @get:Rule val mainRule = MainDispatcherRule()
    private val fees = FakeFees()
    private val sheets = FakeSheets()

    private fun payment(vararg extra: Pair<String, String?>) =
        PaymentViewModel(SavedStateHandle(mapOf("doctorId" to "d1", "patientId" to "p1") + extra), fees)

    private fun entry(id: String, paid: Int, byDoctor: Boolean = false) =
        FeeEntry(id, "p1", "Demo Patient", paidOn = "2026-01-02", kind = "new", price = 300, paid = paid, method = "cash", byDoctor = byDoctor)

    private fun list(doctorId: String): FeesViewModel {
        val doctors = FakeDoctorRepository(demoDoctor()).apply { runBlocking { refreshMyProfile() } }
        return FeesViewModel(SavedStateHandle(mapOf("doctorId" to doctorId)), fees, doctors, FakePatientRepository(), FakeSecretaryRepository(), sheets)
    }

    @Test
    fun `the usual price is filled in and the discount lowers what is paid`() {
        val vm = payment("visitType" to "new", "appointmentId" to "a1")
        assertEquals("300", vm.state.value.paid)
        vm.onDiscount("50")
        assertEquals("250", vm.state.value.paid)
        vm.onPaid("٢٠٠")
        vm.onDiscount("60")
        assertEquals("typed amounts stay", "٢٠٠", vm.state.value.paid)
        assertEquals(40L, vm.state.value.owedAfter)
        vm.save(); vm.save()
        val p = fees.recorded.single()
        assertEquals(listOf(300, 60, 200), listOf(p.price, p.discount, p.paid))
        assertEquals("a1", p.appointmentId)
        assertNotNull(vm.state.value.saved)
    }

    @Test
    fun `wrong amounts are not saved`() {
        val vm = payment()
        for ((price, discount, paid) in listOf(Triple("abc", "", "1"), Triple("100", "101", "0"), Triple("100", "", "1.5"), Triple("0", "", "0"))) {
            vm.onPrice(price); vm.onDiscount(discount); vm.onPaid(paid); vm.save()
        }
        assertTrue(fees.recorded.isEmpty() && vm.state.value.showErrors)
    }

    @Test
    fun `a secretary cannot touch the doctor's price`() {
        fees.fees = fees.fees.copy(freePrices = false)
        val vm = payment()
        vm.onPrice("1"); vm.onDiscount("299")
        assertEquals("300" to "", vm.state.value.price to vm.state.value.discount)
        vm.onKind("procedure")
        vm.onPrice("700")
        assertEquals("but types one where none is set", "700", vm.state.value.paid)
    }

    @Test
    fun `a lost answer still shows what was recorded`() {
        fees.loseAnswer = true
        val vm = payment()
        vm.save()
        assertEquals(300, vm.state.value.saved?.paid)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `without a connection nothing is recorded and the form stays`() {
        val vm = payment()
        fees.offline = true
        vm.save()
        assertNull(vm.state.value.saved)
        assertNotNull(vm.state.value.error)
        fees.offline = false
        vm.save()
        assertEquals(1, fees.recorded.size)
    }

    @Test
    fun `a correction starts from the old line and leaves it out of what is owed`() {
        fees.fees = fees.fees.copy(entries = listOf(entry("old", 100)), owed = 200)
        val vm = payment("correctId" to "old")
        assertEquals("100", vm.state.value.paid)
        assertEquals(0L, vm.state.value.owedBefore)
        assertTrue(vm.state.value.alreadyToday.isEmpty())
        vm.onPaid("300"); vm.save()
        assertEquals("old", fees.recorded.single().replacesId)
    }

    @Test
    fun `an old debt is suggested in full and a second payment today is pointed out`() {
        fees.fees = fees.fees.copy(entries = listOf(entry("e", 150)), owed = 150)
        val vm = payment()
        assertEquals(1, vm.state.value.alreadyToday.size)
        vm.onKind(FeeKind.BALANCE)
        assertEquals("150", vm.state.value.paid)
        vm.save()
        assertEquals(0, fees.recorded.single().price)
    }

    @Test
    fun `a secretary only ever asks for today and cannot correct the doctor's lines`() {
        val vm = list("another-doctor")
        vm.onTab(FeesTab.MONTH)
        vm.refresh()
        assertEquals(FeesTab.DAY, vm.state.value.tab)
        assertTrue(fees.ranges.all { it == Fees.today() to Fees.today() })
        assertFalse(vm.state.value.canCorrect(entry("e", 1, byDoctor = true)))
        assertTrue(vm.state.value.canCorrect(entry("e", 1)))
    }

    @Test
    fun `the doctor's month is exported only after it was logged`() {
        fees.list = listOf(entry("e", 300))
        val vm = list("demo-id")
        vm.onTab(FeesTab.MONTH)
        fees.offline = true
        vm.export("en", "Demo")
        assertTrue(sheets.sheets.isEmpty())
        fees.offline = false
        vm.export("en", "Demo")
        assertEquals(1, fees.logged)
        assertTrue("Demo Patient" in sheets.sheets.single().text)
        assertEquals("text/csv", vm.state.value.share?.mimeType)
        vm.onTab(FeesTab.OWED)
        assertEquals(150L, vm.state.value.balances.single().owed)
    }

    @Test
    fun `a receipt has the doctor's heading and never the signature`() {
        fees.fees = fees.fees.copy(entries = listOf(entry("e", 300)))
        val paper = FakePaper()
        val vm = ReceiptViewModel(SavedStateHandle(mapOf("doctorId" to "d1", "patientId" to "p1", "entryId" to "e")), fees, paper)
        assertTrue(vm.state.value.pages.isNotEmpty())
        vm.onLanguage("en")
        val (doc, setup) = paper.drawn.last()
        assertEquals("en", (doc as Receipt).language)
        assertEquals("Dr Demo", doc.letterhead.nameEn)
        assertFalse(doc.signed)
        assertNull(setup?.signaturePhoto)
        vm.share()
        assertNotNull(vm.state.value.share)
    }
}
