package com.myclinic.app

import androidx.compose.ui.graphics.ImageBitmap
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.prescription.PrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionSetupRepository
import com.myclinic.domain.prescription.PaperDoc
import com.myclinic.domain.prescription.PrescriptionSetup
import java.lang.reflect.Proxy

class FakeSetups(var stored: PrescriptionSetup) : PrescriptionSetupRepository {
    var offline = false
    override suspend fun load() = if (offline) Result.failure(RuntimeException("offline")) else Result.success(stored)
    override suspend fun save(change: (PrescriptionSetup) -> PrescriptionSetup): Result<PrescriptionSetup> {
        stored = change(stored)
        return Result.success(stored)
    }
    override suspend fun pushPending() = Unit
    override suspend fun hasPending() = false
}

class FakePaper : PrescriptionPaper {
    val drawn = mutableListOf<Pair<PaperDoc, PrescriptionSetup?>>()
    override suspend fun pdf(rx: PaperDoc, patientName: String, setup: PrescriptionSetup?): ByteArray {
        drawn += rx to setup
        return ByteArray(1)
    }
    override suspend fun save(bytes: ByteArray, title: String) = ExportedFile("/demo.pdf", "application/pdf", title)
    override suspend fun pages(bytes: ByteArray) = listOf(image)
    override suspend fun signature(setup: PrescriptionSetup?, format: String): ImageBitmap? = null
    private val image = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageBitmap::class.java)) { _, _, _ -> null } as ImageBitmap
}
