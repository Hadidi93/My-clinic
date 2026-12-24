package com.myclinic.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.data.audit.AuditRepository
import com.myclinic.app.data.consults.ConsultRepository
import com.myclinic.app.data.export.RecordPdfWriter
import com.myclinic.app.ui.files.FileRenderer
import com.myclinic.app.ui.patients.PapersProblem
import com.myclinic.app.ui.patients.PatientDetailViewModel
import com.myclinic.domain.record.Attachment
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy

/** Written papers in the PDF: all of them or a clear message, never one missing silently. Demo data only. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportDocumentsTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val repo = FakePatientRepository().apply {
        records.value = listOf(
            PatientRecord(
                Patient(id = "p1", ownerId = "demo-id", fullName = "Demo Patient"),
                attachments = listOf(
                    Attachment(id = "d1", patientId = "p1", section = "documents", docType = "prescription",
                        storagePath = "documents/p1/a.pdf", mimeType = "application/pdf"),
                ),
            ),
        )
    }

    /** Fails the test if used: nothing may be logged or written when a paper is missing. */
    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("${m.name} must not be called") } as T

    private fun problemWith(pdfPages: () -> Pair<List<ImageBitmap>, Boolean>): PapersProblem? {
        var result: PapersProblem? = null
        runTest {
            val vm = PatientDetailViewModel(
                SavedStateHandle(mapOf("patientId" to "p1")), repo, FakeDoctorRepository(demoDoctor()),
                unused<ConsultRepository>(), unused<AuditRepository>(), unused<RecordPdfWriter>(),
                object : FileRenderer {
                    override suspend fun image(bytes: ByteArray, maxPx: Int): ImageBitmap = error("not a photo")
                    override suspend fun pdfPages(bytes: ByteArray, widthPx: Int, maxPages: Int) = pdfPages()
                },
            )
            vm.state.first { it.record != null }
            vm.export("en", withDocuments = true)
            assertNull(vm.exportState.value.share)
            assertEquals(false, vm.exportState.value.working)
            result = vm.exportState.value.papersProblem
        }
        return result
    }

    @Test
    fun `a paper that can't be loaded stops the export`() =
        assertEquals(PapersProblem.NOT_LOADED, problemWith { error("offline") })

    @Test
    fun `too many pages stop the export`() =
        assertEquals(PapersProblem.TOO_MANY, problemWith { emptyList<ImageBitmap>() to true })
}
