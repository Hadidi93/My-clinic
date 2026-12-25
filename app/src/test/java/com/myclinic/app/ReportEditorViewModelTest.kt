package com.myclinic.app

import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.ui.patients.EntryFormViewModel
import com.myclinic.app.ui.prescriptions.PrescriptionViewModel
import com.myclinic.app.ui.reports.ReportEditorViewModel
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.HospitalAdmission
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.record.SurgicalCase
import com.myclinic.domain.report.MedicalReport
import com.myclinic.domain.report.ReportField
import com.myclinic.domain.report.ReportKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Operation reports, discharge summaries and remembered hospitals. Made-up content only. */
class ReportEditorViewModelTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val setups = FakeSetups(PrescriptionSetup(Letterhead(nameEn = "Dr Demo", signature = SignatureFormat.NAME)))
    private val paper = FakePaper()
    private val doctors = FakeDoctorRepository(demoDoctor().copy(verificationStatus = VerificationStatus.VERIFIED))
        .apply { runBlocking { refreshMyProfile() } }
    private val record = PatientRecord(
        patient = Patient(id = "p1", ownerId = "demo-id", fullName = "Demo Patient", ageYears = 40),
        allergies = listOf(Allergy(id = "a1", patientId = "p1", allergen = "Demomycin")),
        surgicalCases = listOf(
            SurgicalCase("c1", "p1", "Demo hernia", "Demo repair", status = "done", operationDate = "2026-01-02", operativeNotes = "Demo steps"),
            SurgicalCase("c2", "p1", "Demo stones", "Demo removal", status = "done", operationDate = "2025-01-02", operativeNotes = "Older steps"),
        ),
        admissions = listOf(HospitalAdmission("s1", "p1", "Demo Hospital", "2026-01-01", "2026-01-06")),
    )
    private val patients = FakePatientRepository().apply { records.value = listOf(record) }

    private fun editor(replaces: String? = null) =
        ReportEditorViewModel(SavedStateHandle(mapOf("patientId" to "p1", "replacesId" to replaces)), patients, doctors, setups, paper)
            .apply { refreshSetup() }

    @Test
    fun `an operation report is filled from the record and stored only after preview and issue`() {
        val vm = editor()
        assertEquals(ReportKind.OPERATION, vm.state.value.kind)
        assertEquals("Demo Hospital", vm.state.value.values["hospital"])
        assertEquals("Dr. Demo", vm.state.value.values["surgeon"])
        assertFalse(vm.state.value.typed)
        vm.issue()
        assertTrue(patients.changes.isEmpty())
        vm.preview()
        assertNotNull(vm.state.value.preview)
        vm.issue(); vm.issue()
        val saved = patients.changes.single()
        assertEquals(RecordTable.MEDICAL_REPORTS, saved.first)
        assertEquals("c1", saved.third.getValue("surgical_case_id").jsonPrimitive.content)
        assertEquals("s1", saved.third.getValue("admission_id").jsonPrimitive.content)
        assertEquals("en", saved.third.getValue("language").jsonPrimitive.content)
        assertEquals(listOf("Demo Hospital"), setups.stored.hospitals)
    }

    @Test
    fun `choosing another operation keeps nothing from the first`() {
        val vm = editor()
        vm.onValue("findings", "Found in the first operation")
        assertTrue(vm.state.value.typed)
        vm.onCase("c2")
        val s = vm.state.value
        assertEquals("", s.values["findings"].orEmpty())
        assertEquals("Older steps", s.values["procedure"])
        assertNull("the stay was for the other operation", s.stayId)
        assertFalse(s.typed)
    }

    @Test
    fun `a missing part or an allergy stops the preview`() {
        val vm = editor()
        vm.onKind(ReportKind.DISCHARGE)
        vm.preview()
        assertEquals(setOf("condition", "warning_signs"), vm.state.value.missing)
        vm.onValue("condition", "Good")
        vm.addCommonWarnings()
        vm.onValue("medicines", "Demomycin 5: once a day")
        vm.preview()
        assertTrue(vm.state.value.askAllergy)
        assertNull(vm.state.value.preview)
        vm.preview(allergyConfirmed = true)
        assertNotNull(vm.state.value.preview)
    }

    @Test
    fun `changing the summary's language keeps what was typed`() {
        val vm = editor()
        vm.onKind(ReportKind.DISCHARGE)
        assertTrue("أيام" in vm.state.value.values.getValue("stay"))
        vm.onValue("condition", "Good")
        vm.onLanguage("en")
        assertTrue("5 days" in vm.state.value.values.getValue("stay"))
        assertEquals("Good", vm.state.value.values["condition"])
    }

    @Test
    fun `a synced record in the background does not touch the text`() {
        val vm = editor()
        vm.onValue("procedure", "")
        patients.records.value = listOf(record.copy(surgicalCases = record.surgicalCases.map { it.copy(operativeNotes = "Changed elsewhere") }))
        vm.refreshSetup()
        assertFalse(vm.state.value.values["procedure"] == "Demo steps")
    }

    @Test
    fun `a template is saved without the patient's own parts`() {
        val vm = editor()
        vm.onValue("findings", "Private finding")
        vm.saveTemplate("Demo template")
        assertTrue(vm.state.value.templateSaved)
        assertFalse(setups.stored.reportTemplates.single().fields.any { it.key == "findings" || it.key == "date" })
        vm.saveTemplate("demo TEMPLATE")
        assertTrue(vm.state.value.templateNameTaken)
    }

    private fun issued(by: String, cancelledAt: String? = null) {
        patients.records.value = listOf(record.copy(reports = listOf(MedicalReport(
            "r1", "p1", ReportKind.OPERATION, issuedAt = "2026-01-03T10:00:00Z", content = listOf(
                ReportField("date", "2026-01-02"), ReportField("diagnosis", "Old text"), ReportField("operation", "x"),
                ReportField("surgeon", "x"), ReportField("procedure", "x"),
            ), createdBy = by, letterhead = Letterhead(nameEn = "Dr Demo"), cancelledAt = cancelledAt))))
    }

    @Test
    fun `a corrected report is stored first, then the old one is cancelled`() {
        issued("demo-id")
        val vm = editor(replaces = "r1")
        assertEquals("Old text", vm.state.value.values["diagnosis"])
        vm.onValue("diagnosis", "New text")
        vm.preview(); vm.issue()
        assertEquals(listOf(vm.state.value.issuedId, "r1"), patients.changes.map { it.second })
        assertEquals("r1", patients.changes[0].third.getValue("replaces_id").jsonPrimitive.content)
        assertTrue("cancelled_at" in patients.changes[1].third)
    }

    @Test
    fun `the viewer cancels a report in its own table`() {
        issued("demo-id")
        val viewer = PrescriptionViewModel(SavedStateHandle(mapOf("patientId" to "p1", "prescriptionId" to "r1")), patients, doctors, setups, paper)
        assertTrue(viewer.state.value.isReport && viewer.state.value.canOutput)
        viewer.cancel("Demo")
        assertEquals(RecordTable.MEDICAL_REPORTS, patients.changes.single().first)
    }

    @Test
    fun `an admission remembers the hospital's name`() {
        val form = EntryFormViewModel(SavedStateHandle(mapOf("patientId" to "p1", "table" to "hospital_admissions")), patients, FakeFacilityRepository(), setups)
        form.onValue("hospital", "New Demo Hospital")
        form.onValue("admitted_on", "2026-02-01")
        form.save()
        assertTrue(form.state.value.finished)
        assertEquals(listOf("New Demo Hospital"), setups.stored.hospitals)
    }
}
