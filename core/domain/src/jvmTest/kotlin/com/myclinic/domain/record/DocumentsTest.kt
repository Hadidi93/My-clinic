package com.myclinic.domain.record

import com.myclinic.domain.forms.FieldError
import com.myclinic.domain.forms.FormCodec
import com.myclinic.domain.forms.FormSpecs
import com.myclinic.domain.forms.Vocabulary
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Photos of written papers in the record. Demo data only. */
class DocumentsTest {
    private val today = LocalDate(2026, 12, 22)

    private fun row(text: String) = CachedRow(RecordTable.ATTACHMENTS, RecordJson.parseToJsonElement(text).jsonObject)

    @Test
    fun `documents are listed newest first, apart from result and wound files`() {
        val record = PatientRecordAssembler.assemble(
            RecordJson.parseToJsonElement("""{"id":"p1","owner_id":"d1","full_name":"Demo"}""").jsonObject,
            listOf(
                row("""{"id":"old","patient_id":"p1","section":"documents","doc_type":"history_sheet","doc_date":"2026-01-05",
                       "storage_path":"documents/p1/a.jpg","mime_type":"image/jpeg"}"""),
                row("""{"id":"new","patient_id":"p1","section":"documents","doc_type":"prescription","doc_date":"2026-12-01",
                       "storage_path":"documents/p1/b.pdf","mime_type":"application/pdf"}"""),
                row("""{"id":"lab","patient_id":"p1","section":"investigations","result_id":"r1",
                       "storage_path":"investigations/p1/c.jpg","mime_type":"image/jpeg"}"""),
                row("""{"id":"gone","patient_id":"p1","section":"documents","doc_type":"other","deleted_at":"2026-12-02T00:00:00Z",
                       "storage_path":"documents/p1/d.jpg","mime_type":"image/jpeg"}"""),
            ),
        )!!
        assertEquals(listOf("new", "old"), record.documents.map { it.id })
    }

    @Test
    fun `the form needs a type, and the date cannot be in the future`() {
        val values = FormCodec.newValues(FormSpecs.DOCUMENT, today = today)
        assertEquals("2026-12-22", values["doc_date"])
        assertTrue(FormCodec.validate(FormSpecs.DOCUMENT, values, today).isEmpty())
        assertEquals(FieldError.REQUIRED, FormCodec.validate(FormSpecs.DOCUMENT, values + ("doc_type" to ""), today)["doc_type"])
        assertEquals(FieldError.DATE_IN_FUTURE, FormCodec.validate(FormSpecs.DOCUMENT, values + ("doc_date" to "2026-12-23"), today)["doc_date"])
    }

    @Test
    fun `every kind of paper has a name in both languages`() {
        DocumentTypes.ALL.forEach { assertTrue(it, Vocabulary.OPTIONS.containsKey(it)) }
    }
}
