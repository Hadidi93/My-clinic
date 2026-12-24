package com.myclinic.domain.prescription

import com.myclinic.domain.consult.ConsultRules
import com.myclinic.domain.model.RecordSection
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.CachedRow
import com.myclinic.domain.record.PatientRecordAssembler
import com.myclinic.domain.record.RecordJson
import com.myclinic.domain.record.RecordTable
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Demo medicines only; numbers are test values, not doses. */
class PrescriptionTest {
    private fun allergy(name: String) = Allergy(id = name, patientId = "p", allergen = name)
    private fun hit(medicine: String, vararg allergies: String) =
        AllergyCheck.matches(medicine, allergies.map(::allergy)).map { it.allergen }

    @Test
    fun `instructions read naturally in both languages`() {
        val item = RxItem("Demo", dose = "قرص", frequency = "every_8h", timing = "after_food", duration = 5, durationUnit = "days", note = "ملاحظة")
        assertEquals("قرص كل 8 ساعات بعد الأكل لمدة 5 أيام. ملاحظة", RxText.instructions(item, "ar"))
        assertEquals("1 tablet once a day for 1 week",
            RxText.instructions(RxItem("Demo", dose = "1 tablet", frequency = "once_daily", duration = 1, durationUnit = "weeks"), "en"))
        assertEquals("", RxText.instructions(RxItem("Demo"), "ar"))
        assertEquals("only a note", RxText.instructions(RxItem("Demo", note = "only a note"), "en"))
    }

    @Test
    fun `Arabic durations use the right word form`() {
        fun d(n: Int, unit: String = "days") = RxText.duration(n, unit, "ar").removePrefix("لمدة ")
        assertEquals(listOf("يوم واحد", "يومين", "3 أيام", "10 أيام", "11 يومًا", "30 يومًا", "100 يوم", "105 أيام"),
            listOf(1, 2, 3, 10, 11, 30, 100, 105).map { d(it) })
        assertEquals("أسبوعين", d(2, "weeks"))
        assertEquals("3 أشهر", d(3, "months"))
    }

    @Test
    fun `typed doses are cleaned so they can't be misread`() {
        assertEquals("0.5 mg", RxRules.clean("٠٫٥  mg"))
        assertEquals("0.5 mg", RxRules.clean(".5 mg"))
        assertEquals("10.5", RxRules.clean("10.5"))
        assertEquals("100 mg", RxRules.clean("١٠٠ mg"))
        assertEquals("1.5", RxRules.clean("1٫5"))
        assertEquals("Demo 5 mg. Take", RxRules.clean("Demo 5 mg. Take"))
        assertNull(RxRules.clean(RxItem("x", dose = "  ", durationUnit = "days")).durationUnit)
    }

    @Test
    fun `allergy names are found however they are typed`() {
        assertEquals(listOf("Demomycin"), hit("DEMOMYCIN 000 mg tablets", "Demomycin", "Otherdrug"))
        assertEquals(listOf("Demomycin allergy"), hit("Demomycin", "Demomycin allergy"))
        assertEquals(listOf("demo-mycin forte"), hit("Mycin", "demo-mycin forte"))
        assertEquals(listOf("بنسلين"), hit("البنسلين حقن", "بنسلين"))
        assertEquals(listOf("ASA"), hit("ASA 000", "ASA"))
    }

    @Test
    fun `ordinary words don't cause false alarms`() {
        assertTrue(hit("Alphadrug tablets", "Betadrug tablets").isEmpty())
        assertTrue(hit("Alpha acid", "Beta acid").isEmpty())
        assertTrue(hit("Nasalphen", "ASA").isEmpty())
        assertTrue(hit("Alpha", "").isEmpty())
        assertTrue(hit("شراب الفا", "شراب بيتا").isEmpty())
    }

    @Test
    fun `my medicine list remembers the latest instructions once`() {
        val setup = PrescriptionSetup()
            .remember(listOf(RxItem("Alpha 1", dose = "a"), RxItem("Beta", dose = "b")))
            .remember(listOf(RxItem(" alpha 1 ", dose = "new", note = "for this patient", allergyConfirmed = true)))
        assertEquals(listOf("alpha 1", "Beta"), setup.medicines.map { it.name })
        assertEquals("new", setup.medicines.first().dose)
        assertNull("notes to one patient are not reused", setup.medicines.first().note)
        assertFalse("an allergy confirmation is never reused", setup.medicines.first().allergyConfirmed)
        assertEquals(listOf("Beta"), setup.suggestions("BE").map { it.name })
    }

    @Test
    fun `a signature can only be printed if it exists`() {
        fun setup(format: String) = PrescriptionSetup(Letterhead(nameEn = "Dr Demo", signature = format))
        assertFalse(setup(SignatureFormat.BLANK).canSign)
        assertFalse(setup(SignatureFormat.DRAWN).canSign)
        assertFalse(setup(SignatureFormat.PHOTO).canSign)
        assertTrue(setup(SignatureFormat.NAME).canSign)
        assertTrue(setup(SignatureFormat.DRAWN).copy(signatureDrawing = listOf(listOf(0f, 0f, 1f, 1f))).canSign)
    }

    @Test
    fun `ink is taken from a photo with a shadow, and an empty page is refused`() {
        val w = 200; val h = 100
        // Paper getting darker to the right, with a dark line from (50,40) to (149,44).
        fun page(line: Boolean) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (line && y in 40..44 && x in 50..149) 30 else 240 - x / 2
        }
        val ink = InkExtractor.extract(page(true), w, h)
        assertNotNull(ink)
        assertEquals(100 to 5, ink!!.width to ink.height)
        assertTrue(ink.mask.all { it })
        assertNull(InkExtractor.extract(page(false), w, h))
    }

    @Test
    fun `prescriptions load from the offline copy, newest first, and stay out of consults`() {
        fun row(id: String, at: String) = CachedRow(RecordTable.PRESCRIPTIONS, RecordJson.parseToJsonElement(
            """{"id":"$id","patient_id":"p","issued_at":"$at","items":[{"name":"Demo","duration_unit":"days"}],"letterhead":{"name_en":"Dr Demo"},"unknown":1}""",
        ).jsonObject)
        val record = PatientRecordAssembler.assemble(
            RecordJson.parseToJsonElement("""{"id":"p","owner_id":"o","full_name":"Demo"}""").jsonObject,
            listOf(row("old", "2026-01-01T08:00:00Z"), row("new", "2026-02-01T08:00:00Z")),
        )!!
        assertEquals(listOf("new", "old"), record.prescriptions.map { it.id })
        assertEquals("Dr Demo", record.prescriptions.first().letterhead.nameEn)
        assertFalse(RecordTable.PRESCRIPTIONS in ConsultRules.tablesFor(RecordSection.entries.toSet()))
    }
}
