package com.myclinic.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.prescription.PrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionSetupRepository
import com.myclinic.app.ui.prescriptions.PrescriptionEditorViewModel
import com.myclinic.app.ui.prescriptions.PrescriptionSetupViewModel
import com.myclinic.app.ui.prescriptions.PrescriptionViewModel
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxTemplate
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.Medication
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordTable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy

/** Writing, printing and cancelling prescriptions. Made-up patients and medicines only. */
class PrescriptionViewModelsTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private class FakeSetups(var stored: PrescriptionSetup) : PrescriptionSetupRepository {
        var offline = false
        override suspend fun load() = if (offline) Result.failure(RuntimeException("offline")) else Result.success(stored)
        override suspend fun save(change: (PrescriptionSetup) -> PrescriptionSetup): Result<PrescriptionSetup> {
            stored = change(stored)
            return Result.success(stored)
        }
        override suspend fun pushPending() = Unit
        override suspend fun hasPending() = false
    }

    private class FakePaper : PrescriptionPaper {
        val drawn = mutableListOf<Pair<Prescription, PrescriptionSetup?>>()
        override suspend fun pdf(rx: Prescription, patientName: String, setup: PrescriptionSetup?): ByteArray {
            drawn += rx to setup
            return ByteArray(1)
        }
        override suspend fun save(bytes: ByteArray, title: String) = ExportedFile("/demo.pdf", "application/pdf", title)
        override suspend fun pages(bytes: ByteArray) = listOf(image)
        override suspend fun signature(setup: PrescriptionSetup?, format: String): ImageBitmap? = null
        private val image = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageBitmap::class.java)) { _, _, _ -> null } as ImageBitmap
    }

    private val head = Letterhead(nameEn = "Dr Demo", signature = SignatureFormat.NAME)
    private val setups = FakeSetups(PrescriptionSetup(head))
    private val paper = FakePaper()
    private val doctors = FakeDoctorRepository(demoDoctor().copy(verificationStatus = VerificationStatus.VERIFIED))
        .apply { runBlocking { refreshMyProfile() } }
    private val record = PatientRecord(
        patient = Patient(id = "p1", ownerId = "demo-id", fullName = "Demo Patient", ageYears = 40, primaryDiagnosis = "Demo diagnosis"),
        allergies = listOf(Allergy(id = "a1", patientId = "p1", allergen = "Demomycin")),
        medications = listOf(Medication(id = "m1", patientId = "p1", name = "Alreadytaken", isCurrent = true)),
    )
    private val patients = FakePatientRepository().apply { records.value = listOf(record) }

    private fun editor() = PrescriptionEditorViewModel(SavedStateHandle(mapOf("patientId" to "p1")), patients, doctors, setups, paper)
        .apply { refreshSetup() }

    private fun PrescriptionEditorViewModel.add(name: String, confirmed: Boolean = false) {
        addMedicine(); onName(name); onFrequency("twice_daily"); saveMedicine(confirmed)
    }

    @Test
    fun `a prescription is stored only after preview and issue`() {
        val vm = editor()
        vm.add("Safe 5")
        vm.issue()
        assertTrue("nothing is stored without a preview", patients.changes.isEmpty())
        vm.preview()
        assertNotNull(vm.state.value.preview)
        vm.issue()
        vm.issue()
        val rx = patients.changes.single { it.first == RecordTable.PRESCRIPTIONS }
        assertEquals(vm.state.value.issuedId, rx.second)
        assertEquals("Safe 5", rx.third.getValue("items").jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals(listOf("Safe 5"), setups.stored.medicines.map { it.name })
    }

    @Test
    fun `a change after the preview needs a new preview`() {
        val vm = editor()
        vm.add("Safe 5")
        vm.preview()
        vm.onNotes("changed")
        vm.issue()
        assertTrue(patients.changes.isEmpty())
    }

    @Test
    fun `an allergic medicine needs a clear yes`() {
        val vm = editor()
        vm.add("DEMOMYCIN 5")
        assertTrue(vm.state.value.draft!!.askAllergy)
        assertTrue(vm.state.value.items.isEmpty())
        vm.saveMedicine(confirmed = true)
        assertTrue(vm.state.value.items.single().allergyConfirmed)
        // Renaming it to another allergic name asks again.
        vm.editMedicine(0); vm.onName("Demomycin forte"); vm.saveMedicine()
        assertTrue(vm.state.value.draft!!.askAllergy)
    }

    @Test
    fun `a template with an allergic medicine can't be issued until it is confirmed`() {
        setups.stored = setups.stored.copy(templates = listOf(RxTemplate("t", "Demo", listOf(RxItem("Demomycin", allergyConfirmed = true)))))
        val vm = editor()
        vm.useTemplate(setups.stored.templates.single())
        assertFalse(vm.state.value.canIssue)
        vm.preview()
        assertNull(vm.state.value.preview)
        vm.editMedicine(0); vm.saveMedicine(confirmed = true)
        assertTrue(vm.state.value.canIssue)
    }

    @Test
    fun `diagnosis and signature are printed only when switched on`() {
        val vm = editor()
        vm.add("Safe 5")
        assertFalse("off unless the doctor's default is on", vm.state.value.printDiagnosis)
        assertTrue("a ready signature starts switched on", vm.state.value.printSignature)
        vm.preview()
        assertNull(paper.drawn.last().first.diagnosis)
        assertTrue(paper.drawn.last().first.signed)
        vm.onPrintDiagnosis(true); vm.onPrintSignature(false); vm.preview()
        assertEquals("Demo diagnosis", paper.drawn.last().first.diagnosis)
        assertFalse(paper.drawn.last().first.signed)
        vm.onPrintDiagnosis(false); vm.preview(); vm.issue()
        assertEquals(JsonNull, patients.changes.first().third["diagnosis"])
        vm.refreshSetup()
        assertFalse("returning to the screen keeps my choice", vm.state.value.printSignature)
    }

    @Test
    fun `medicines join the drug history once, or not at all`() {
        val vm = editor()
        vm.add("Safe 5"); vm.add("alreadytaken")
        vm.preview(); vm.issue()
        assertEquals(listOf("Safe 5"), patients.changes.filter { it.first == RecordTable.MEDICATIONS }
            .map { it.third.getValue("name").jsonPrimitive.content })
        patients.changes.clear()
        editor().apply { add("Safe 5"); onAddToHistory(false); preview(); issue() }
        assertEquals(listOf(RecordTable.PRESCRIPTIONS), patients.changes.map { it.first })
    }

    @Test
    fun `an unapproved doctor or an empty paper can't issue`() {
        assertFalse(editor().state.value.canIssue)
        setups.stored = PrescriptionSetup()
        assertFalse(editor().apply { add("Safe 5") }.state.value.canIssue)
        setups.stored = PrescriptionSetup(head)
        doctors.stored = demoDoctor()
        runBlocking { doctors.refreshMyProfile() }
        assertFalse(editor().apply { add("Safe 5") }.state.value.canIssue)
    }

    @Test
    fun `offline without a stored paper shows an error and overwrites nothing`() {
        setups.offline = true
        val s = editor().state.value
        assertNotNull(s.setupError)
        assertNull(s.setup)
    }

    private fun issued(by: String, cancelledAt: String? = null) {
        patients.records.value = listOf(record.copy(prescriptions = listOf(
            Prescription(id = "rx", patientId = "p1", createdBy = by, issuedAt = "2026-12-24T10:00:00Z",
                items = listOf(RxItem("Safe 5")), letterhead = head, signed = true, cancelledAt = cancelledAt),
        )))
    }

    private fun viewer() = PrescriptionViewModel(
        SavedStateHandle(mapOf("patientId" to "p1", "prescriptionId" to "rx")), patients, doctors, setups, paper,
    )

    @Test
    fun `only the writer can print or share, with their own signature`() {
        issued("demo-id")
        val mine = viewer()
        mine.print()
        assertNotNull(mine.state.value.print)
        assertNotNull(paper.drawn.last().second)
        issued("another-doctor")
        val other = viewer()
        other.print(); other.share()
        assertNull(other.state.value.print)
        assertNull(other.state.value.share)
        assertNull("my signature is never put on a colleague's prescription", paper.drawn.last().second)
        assertTrue("the main doctor can still cancel it", other.state.value.canCancel)
    }

    @Test
    fun `cancelling records the reason, and a cancelled one can't be printed or cancelled again`() {
        issued("demo-id")
        viewer().cancel(" Demo reason ")
        val change = patients.changes.single()
        assertEquals("rx", change.second)
        assertEquals("Demo reason", change.third.getValue("cancel_reason").jsonPrimitive.content)
        assertEquals("nothing else is touched", setOf("cancelled_at", "cancel_reason"), change.third.keys)
        issued("demo-id", cancelledAt = "2026-12-24T11:00:00Z")
        val vm = viewer()
        vm.print(); vm.cancel("again")
        assertNull(vm.state.value.print)
        assertEquals(1, patients.changes.size)
    }

    @Test
    fun `the paper starts from my profile and needs a real signature before saving`() {
        setups.stored = PrescriptionSetup()
        val vm = PrescriptionSetupViewModel(setups, doctors, paper)
        assertEquals("Dr Demo", vm.state.value.setup!!.letterhead.nameEn)
        assertEquals("my private phone number is not copied", "", vm.state.value.setup!!.letterhead.phone)
        vm.onHead { it.copy(signature = SignatureFormat.DRAWN) }
        vm.save()
        assertFalse(vm.state.value.saved)
        vm.onDrawn(listOf(listOf(0f, 0f, 1f, 1f)))
        vm.save()
        assertTrue(vm.state.value.saved)
        assertTrue(setups.stored.canSign)
        vm.removeSignature()
        assertTrue("deleted at once", setups.stored.signatureDrawing.isEmpty())
        assertEquals(SignatureFormat.BLANK, setups.stored.letterhead.signature)
    }
}
