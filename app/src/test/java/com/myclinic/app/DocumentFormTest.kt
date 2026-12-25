package com.myclinic.app

import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.data.files.PickedFile
import com.myclinic.app.ui.patients.EntryFormViewModel
import com.myclinic.domain.record.Attachment
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Adding and editing photos of written papers. Demo data only. */
class DocumentFormTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val repo = FakePatientRepository().apply {
        records.value = listOf(
            PatientRecord(
                Patient(id = "p1", ownerId = "demo-id", fullName = "Demo Patient"),
                attachments = listOf(
                    Attachment(id = "d1", patientId = "p1", section = "documents", docType = "prescription",
                        storagePath = "documents/p1/a.jpg", mimeType = PickedFile.MIME_JPEG),
                    Attachment(id = "lab", patientId = "p1", section = "investigations", resultId = "r1",
                        storagePath = "investigations/p1/b.jpg", mimeType = PickedFile.MIME_JPEG),
                ),
            ),
        )
    }

    private fun form(entryId: String? = null) = EntryFormViewModel(
        SavedStateHandle(mapOf("patientId" to "p1", "table" to "attachments", "entryId" to entryId, "requestId" to null)),
        repo,
        FakeFacilityRepository(),
        FakeSetups(com.myclinic.domain.prescription.PrescriptionSetup()),
    )

    @Test
    fun `a document needs at least one photo or PDF`() {
        val vm = form()
        vm.save()
        assertTrue(vm.state.value.fileMissing)
        assertFalse(vm.state.value.finished)
        assertTrue(repo.documents.isEmpty())
    }

    @Test
    fun `every page becomes a document with the same type and note`() {
        val vm = form()
        vm.onValue("doc_type", "history_sheet")
        vm.onValue("caption", "Demo note")
        vm.onFile { PickedFile(ByteArray(1), PickedFile.MIME_JPEG, null) }
        vm.onFile { PickedFile(ByteArray(2), PickedFile.MIME_PDF, "demo.pdf") }
        vm.save()
        assertTrue(vm.state.value.finished)
        assertEquals(2, repo.documents.size)
        assertTrue(repo.documents.all { (values, _) -> values["doc_type"] == "history_sheet" && values["caption"] == "Demo note" })
    }

    @Test
    fun `editing shows only that document and never asks for a new file`() {
        val vm = form(entryId = "d1")
        assertFalse(vm.canAttachFiles)
        assertEquals(listOf("d1"), vm.state.value.attachments.map { it.id })
    }
}
