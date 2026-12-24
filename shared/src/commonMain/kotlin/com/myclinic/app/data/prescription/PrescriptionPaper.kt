package com.myclinic.app.data.prescription

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.ui.files.FileRenderer
import com.myclinic.domain.prescription.LogoChoice
import com.myclinic.domain.prescription.PaperStyle
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.SignatureFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Each phone's own PDF writer for A5 pages. */
interface PaperPdfWriter {
    suspend fun render(draw: (PaperCanvas) -> Unit): ByteArray
    /** Puts the PDF in the private temporary export folder (emptied at every start) for the print or share sheet. */
    suspend fun save(bytes: ByteArray, title: String): ExportedFile
}

/** Turns a prescription into its finished paper: the same PDF is previewed, printed and shared. */
interface PrescriptionPaper {
    /**
     * [setup] is the writing doctor's own setup (signature and logo photo);
     * null when someone else looks at the prescription.
     */
    suspend fun pdf(rx: Prescription, patientName: String, setup: PrescriptionSetup?): ByteArray
    suspend fun save(bytes: ByteArray, title: String): ExportedFile
    /** The pages as pictures for the screen. */
    suspend fun pages(bytes: ByteArray): List<ImageBitmap>
    /** The signature picture in [format], as it will be printed; null if there is none. */
    suspend fun signature(setup: PrescriptionSetup?, format: String): ImageBitmap?
}

class PdfPrescriptionPaper(
    private val pdf: PaperPdfWriter,
    private val renderer: FileRenderer,
) : PrescriptionPaper {
    override suspend fun pdf(rx: Prescription, patientName: String, setup: PrescriptionSetup?): ByteArray = withContext(Dispatchers.Default) {
        val head = rx.letterhead
        val modern = head.style == PaperStyle.MODERN
        val accent = if (head.style == PaperStyle.SIMPLE) Color.Black else TEAL
        val logo = if (head.logo == LogoChoice.PHOTO) {
            setup?.logoPhoto?.let { photo(it, 512) }
        } else {
            PaperPictures.logo(head.logo, if (modern) Color.White else accent, if (modern) TEAL else Color.White)
        }
        val sheet = PrescriptionSheet(rx, patientName, logo, PaperPictures.rxSymbol(accent), if (rx.signed) signature(setup, head.signature) else null)
        pdf.render { PrescriptionLayout.draw(it, sheet) }
    }

    override suspend fun save(bytes: ByteArray, title: String): ExportedFile = pdf.save(bytes, title)

    override suspend fun pages(bytes: ByteArray): List<ImageBitmap> = renderer.pdfPages(bytes, 1080, 10).first

    override suspend fun signature(setup: PrescriptionSetup?, format: String): ImageBitmap? = withContext(Dispatchers.Default) {
        when (format) {
            SignatureFormat.DRAWN -> setup?.signatureDrawing?.let(PaperPictures::drawing)
            SignatureFormat.PHOTO -> setup?.signaturePhoto?.let { photo(it, 700) }?.let(PaperPictures::fromPhoto)
            else -> null
        }
    }

    private suspend fun photo(base64: String, maxPx: Int): ImageBitmap? = try {
        renderer.image(decode(base64), maxPx)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    @OptIn(ExperimentalEncodingApi::class)
    companion object {
        private val TEAL = Color(0xFF0B6E79)
        fun encode(bytes: ByteArray): String = Base64.encode(bytes)
        fun decode(text: String): ByteArray = Base64.decode(text)
    }
}
