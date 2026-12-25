package com.myclinic.domain.report

import com.myclinic.domain.consult.ConsultRules
import com.myclinic.domain.forms.FieldError
import com.myclinic.domain.forms.FormCodec
import com.myclinic.domain.forms.FormSpecs
import com.myclinic.domain.model.RecordSection
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.record.Admissions
import com.myclinic.domain.record.DuplicateCheck
import com.myclinic.domain.record.HospitalAdmission
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.record.SurgicalCase
import com.myclinic.domain.record.TimelineBuilder
import com.myclinic.domain.record.TimelineKind
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hospital stays, operation reports and discharge summaries. Made-up content only. */
class ReportTest {
    private val stay = HospitalAdmission("s1", "p1", "Demo Hospital", "2026-01-01", "2026-01-06", "Demo reason")
    private val case = SurgicalCase("c1", "p1", "Demo hernia", plannedOperation = "Demo repair", status = "done", operationDate = "2026-01-02",
        operativeNotes = "Closed with no.1 suture")
    private val record = PatientRecord(Patient("p1", "d1", "Demo Patient"), surgicalCases = listOf(case), admissions = listOf(stay))
    private val today = LocalDate(2026, 2, 1)

    @Test
    fun `the length of a stay`() {
        assertEquals(5, stay.days(today))
        assertEquals("one day at least", 1, stay.copy(dischargedOn = "2026-01-01").days(today))
        assertEquals(31, stay.copy(dischargedOn = null).days(today))
    }

    @Test
    fun `the date out cannot come before the date in, nor either in the future`() {
        fun check(from: String, to: String) =
            FormCodec.validate(FormSpecs.ADMISSION, mapOf("hospital" to "Demo", "admitted_on" to from, "discharged_on" to to), today)
        assertEquals(mapOf("discharged_on" to FieldError.OUT_BEFORE_IN), check("2026-01-05", "2026-01-04"))
        assertTrue(check("2026-01-05", "2026-01-05").isEmpty())
        assertTrue(check("2026-01-05", "").isEmpty())
        assertEquals(FieldError.DATE_IN_FUTURE, check("2026-02-02", "")["admitted_on"])
    }

    @Test
    fun `warns about the same stay twice or two stays at once`() {
        fun clash(hospital: String, from: String, to: String?) =
            DuplicateCheck.find(record, RecordTable.HOSPITAL_ADMISSIONS, mapOf("hospital" to hospital, "admitted_on" to from, "discharged_on" to to.orEmpty()))
        assertNotNull(clash("demo hospital ", "2026-01-01", null))
        assertNotNull("overlaps", clash("Other", "2026-01-05", null))
        assertNull("moved to another hospital the same day", clash("Other", "2026-01-06", null))
        assertNull(clash("Demo Hospital", "2026-01-20", null))
        assertNull("before it", clash("Other", "2025-12-20", "2026-01-01"))
    }

    @Test
    fun `in hospital now lists only open stays of patients who were not deleted`() {
        val open = stay.copy(id = "s2", dischargedOn = null)
        val records = listOf(record, record.copy(admissions = listOf(open)), PatientRecord(record.patient.copy(deletedAt = "2026-01-01T00:00:00Z"), admissions = listOf(open)))
        assertEquals(listOf("s2"), Admissions.inHospitalNow(records).map { it.admission.id })
    }

    @Test
    fun `an operation report starts from the record`() {
        val start = Reports.operationStart(record, Reports.defaultCase(record), Reports.stayOf(record, case), "Dr Demo Surgeon")
        assertEquals("Demo Hospital", start["hospital"])
        assertEquals("2026-01-02", start["date"])
        assertEquals("Dr. Demo Surgeon", start["surgeon"])
        assertTrue(Reports.missing(ReportKind.OPERATION, start).isEmpty())
        val content = Reports.content(ReportKind.OPERATION, start + ("drains" to "٢ drains") + ("findings" to "  "))
        assertEquals("Closed with no.1 suture", content.first { it.key == "procedure" }.text)
        assertEquals("2 drains", content.first { it.key == "drains" }.text)
        assertTrue(content.none { it.key == "findings" })
        assertEquals("02/01/2026", Reports.printed(ReportKind.OPERATION, content.first { it.key == "date" }))
    }

    @Test
    fun `a discharge summary follows the language but keeps what was typed`() {
        val en = Reports.dischargeStart(record, Reports.caseOf(record, stay), stay, "en")
        val ar = Reports.dischargeStart(record, case, stay, "ar")
        assertEquals("Demo Hospital, 01/01/2026 to 06/01/2026 (5 days)", en["stay"])
        assertEquals("Demo Hospital، من 01/01/2026 إلى 06/01/2026 (5 أيام)", ar["stay"])
        assertEquals("Demo repair (02/01/2026)", en["operation"])
        val switched = Reports.refill(en + ("condition" to "Good") + ("diagnosis" to "Mine"), en, ar)
        assertEquals(ar["stay"], switched["stay"])
        assertEquals("Good", switched["condition"])
        assertEquals("Mine", switched["diagnosis"])
        assertEquals(setOf("condition", "warning_signs"), Reports.missing(ReportKind.DISCHARGE, en))
    }

    @Test
    fun `medicines use the summary's language`() {
        val rx = Prescription("r", "p1", language = "ar", items = listOf(RxItem("Demo 5", frequency = "twice_daily", instructions = "مرتين يوميًا")))
        assertEquals("Demo 5: مرتين يوميًا", Reports.medicinesText(rx, "ar"))
        assertEquals("Demo 5: twice a day", Reports.medicinesText(rx, "en"))
    }

    @Test
    fun `templates never carry one patient's findings to another`() {
        val values = Reports.fields(ReportKind.OPERATION).associate { it.key to "text ${it.key}" }
        val saved = Reports.templateFields(ReportKind.OPERATION, values).map { it.key }
        for (own in listOf("findings", "complications", "date", "surgeon", "assistants", "hospital")) assertFalse(own, own in saved)
        val medicines = Reports.templateFields(ReportKind.DISCHARGE, mapOf("medicines" to "x", "condition" to "x", "stay" to "x", "instructions" to "x"))
        assertEquals(listOf("instructions"), medicines.map { it.key })
        val t = ReportTemplate("t", "Demo", ReportKind.OPERATION, "en", listOf(ReportField("operation", "Template op"), ReportField("drains", "None")))
        assertEquals(mapOf("operation" to "Mine", "drains" to "None"), Reports.apply(t, mapOf("operation" to "Mine", "drains" to "")))
    }

    @Test
    fun `hospital names are remembered once and offered while typing`() {
        val setup = PrescriptionSetup().rememberHospital("Demo General").rememberHospital("Second Demo").rememberHospital(" demo general ")
        assertEquals(listOf("demo general", "Second Demo"), setup.hospitals)
        assertEquals(listOf("demo general", "Second Demo"), setup.hospitalSuggestions("dem"))
        assertEquals(listOf("Second Demo"), setup.hospitalSuggestions("sec"))
        assertTrue(setup.hospitalSuggestions("Second Demo").isEmpty())
    }

    @Test
    fun `stays can be shared in a consult, reports never`() {
        val shared = ConsultRules.tablesFor(RecordSection.entries.toSet())
        assertTrue(RecordTable.HOSPITAL_ADMISSIONS in shared)
        assertFalse(RecordTable.MEDICAL_REPORTS in shared)
        assertFalse(RecordTable.HOSPITAL_ADMISSIONS in ConsultRules.tablesFor(setOf(RecordSection.MEDICATIONS)))
    }

    @Test
    fun `the timeline shows both ends of a stay and leaves out cancelled reports`() {
        fun report(id: String, cancelled: String?) = MedicalReport(id, "p1", ReportKind.OPERATION, issuedAt = "2026-01-03T10:00:00Z",
            content = listOf(ReportField("operation", "Demo repair")), cancelledAt = cancelled)
        val events = TimelineBuilder.build(record.copy(reports = listOf(report("a", null), report("b", "2026-01-03T11:00:00Z"))))
        assertEquals(1, events.count { it.kind == TimelineKind.OPERATION_REPORT })
        assertEquals(listOf("2026-01-06", "2026-01-01"), events.filter { it.table == RecordTable.HOSPITAL_ADMISSIONS }.map { it.at })
    }
}
