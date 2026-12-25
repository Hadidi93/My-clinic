package com.myclinic.domain.fees

import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.record.HospitalAdmission
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.PatientSummaries
import com.myclinic.domain.record.RecordJson
import kotlinx.datetime.LocalDate
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** Payments and receipts. Made-up amounts only. */
class FeesTest {
    private fun entry(kind: String, price: Int, discount: Int, paid: Int, method: String? = "cash", voided: Boolean = false) =
        FeeEntry("e1234567-0000", "p1", "=Demo, Patient", paidOn = "2026-01-02", kind = kind, price = price, discount = discount, paid = paid,
            method = method, voidedAt = if (voided) "2026-01-02T10:00:00Z" else null)

    @Test
    fun `amounts are whole pounds in any digits`() {
        assertEquals(1500, Fees.parse(" 1,500 "))
        assertEquals(1500, Fees.parse("١٥٠٠"))
        assertEquals(0, Fees.parse("0"))
        listOf("", "1.5", "1,50", "-5", "abc", "99999999", "15 00").forEach { assertNull(it, Fees.parse(it)) }
        assertEquals("1,234,567 EGP", Fees.money(1234567, "en"))
        assertEquals("-300", Fees.plain(-300))
    }

    @Test
    fun `totals leave out cancelled lines and count old debts as received only`() {
        val t = Fees.totals(listOf(
            entry("new", 300, 50, 100), entry("new", 300, 0, 300, "card"), entry("balance", 0, 0, 150),
            entry("new", 900, 0, 900, voided = true), entry("follow_up", 100, 0, 120),
        ))
        assertEquals(670L, t.collected)
        assertEquals(mapOf("cash" to 370L, "card" to 300L), t.byMethod)
        assertEquals(700L, t.charged)
        assertEquals(50L, t.discounts)
        assertEquals(150L, t.unpaid)
        assertEquals(3, t.visits)
    }

    @Test
    fun `a month has its real last day`() {
        assertEquals(LocalDate(2028, 2, 1) to LocalDate(2028, 2, 29), Fees.month(LocalDate(2028, 2, 14)))
        assertEquals(LocalDate(2026, 12, 1) to LocalDate(2026, 12, 31), Fees.month(LocalDate(2026, 12, 31)))
    }

    @Test
    fun `the spreadsheet is safe to open and has no cancelled lines`() {
        val text = Fees.sheet(listOf(entry("new", 300, 0, 300), entry("new", 999, 0, 999, voided = true)), LocalDate(2026, 1, 1), LocalDate(2026, 1, 31), "en").text
        assertTrue("\"'=Demo, Patient\"" in text)
        assertFalse("999" in text)
    }

    @Test
    fun `a receipt shows what is left and no procedure`() {
        val en = Receipt(entry("procedure", 500, 100, 250), "en", Letterhead()).lines.toMap()
        assertEquals("Medical service", en["For"])
        assertEquals("150 EGP", en["Still owed"])
        assertEquals("E1234567", en["Receipt no."])
        val old = Receipt(entry("balance", 0, 0, 150), "ar", Letterhead()).lines
        assertFalse(old.any { it.first == "السعر" || it.first == "المتبقي" })
    }

    @Test
    fun `the server's answer is read`() {
        val p = RecordJson.decodeFromString(PatientFees.serializer(),
            """{"patient_name":"Demo","today":"2026-01-02","prices":{"new":300},"special_prices":{},"free_prices":true,"owed":150,"entries":[
               {"id":"a","patient_id":"p","patient_name":"Demo","appointment_id":null,"paid_on":"2026-01-02","kind":"new","price":300,"discount":0,
                "paid":150,"method":"cash","replaces_id":null,"created_at":"x","by_doctor":true,"recorded_by":"Dr","voided_at":null,"void_reason":null}]}""")
        assertEquals(300, p.prices["new"])
        assertEquals(150, p.entries.single().rest)
        assertTrue(RecordJson.decodeFromString(FeeSettings.serializer(), "{}").prices.isEmpty())
        assertEquals("Dr Demo", RecordJson.decodeFromString(FeeLetterhead.serializer(), """{"doctor_name":"Dr Demo","letterhead":{},"logo_photo":null}""").ready.nameEn)
    }

    @Test
    fun `the patient list knows who is in hospital`() {
        val patient = Patient(id = "p1", ownerId = "d", fullName = "Demo")
        val today = LocalDate(2026, 1, 5)
        fun hospital(vararg stays: HospitalAdmission) = PatientSummaries.from(PatientRecord(patient, admissions = stays.toList()), today).inHospital
        assertEquals("Demo B", hospital(
            HospitalAdmission("1", "p1", "Demo A", "2026-01-01", "2026-01-02"), HospitalAdmission("2", "p1", "Demo B", "2026-01-04")))
        assertNull(hospital(HospitalAdmission("1", "p1", "Demo A", "2026-01-01", "2026-01-02")))
    }
}
