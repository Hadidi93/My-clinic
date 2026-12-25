package com.myclinic.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.myclinic.app.data.export.AndroidPaperPdfWriter
import com.myclinic.app.data.prescription.PdfPrescriptionPaper
import com.myclinic.app.ui.files.AndroidFileRenderer
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.LogoChoice
import com.myclinic.domain.prescription.PaperStyle
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxText
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.report.MedicalReport
import com.myclinic.domain.report.ReportKind
import com.myclinic.domain.report.Reports
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Makes real prescription PDFs on an Android device (the CI emulator) and
 * saves the pages as pictures to look at. Made-up content only.
 */
class PrescriptionPaperDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val paper = PdfPrescriptionPaper(AndroidPaperPdfWriter(context), AndroidFileRenderer(context))

    /** A dark line on greyish paper, like a photo of a signature. */
    private fun signaturePhoto(): String {
        val photo = Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888)
        Canvas(photo).apply {
            drawColor(Color.rgb(205, 200, 195))
            drawLine(100f, 200f, 500f, 90f, Paint().apply { color = Color.rgb(20, 20, 60); strokeWidth = 9f; isAntiAlias = true })
        }
        return PdfPrescriptionPaper.encode(ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray())
    }

    private fun page(name: String, style: String, logo: String, signature: String, language: String = "ar", items: Int = 3): List<ImageBitmap> = runBlocking {
        val head = Letterhead(
            nameAr = "د. تجريبي أحمد", nameEn = "Dr Demo Ahmed", titleAr = "استشاري جراحة تجريبية", titleEn = "Demo Consultant Surgeon",
            workplaceAr = "عيادة تجريبية", workplaceEn = "Demo Clinic", address = "12 شارع تجريبي", phone = "0100 000 0000", hours = "5–9",
            style = style, logo = logo, initials = "DA", signature = signature, language = language,
        )
        val wave = (0..60).flatMap { i -> listOf(0.1f + i * 0.013f, 0.5f + 0.35f * kotlin.math.sin(i / 4f)) }
        val setup = PrescriptionSetup(head, signatureDrawing = listOf(wave), signaturePhoto = signaturePhoto())
        val rx = Prescription(
            id = "demo", patientId = "demo", issuedAt = "2026-12-24T10:00:00Z", language = language, patientAge = 45,
            diagnosis = if (language == "ar") "تشخيص تجريبي" else "Demo diagnosis",
            items = (1..items).map { i ->
                RxItem("Demo medicine $i", dose = if (language == "ar") "قرص" else "1 tablet", frequency = "every_8h", timing = "after_food", duration = 5)
                    .let { it.copy(instructions = RxText.instructions(it, language)) }
            },
            followUpOn = "2027-01-05", letterhead = head, signed = true,
        )
        val pages = paper.pages(paper.pdf(rx, if (language == "ar") "مريض تجريبي" else "Demo Patient", setup))
        val dir = File(context.filesDir, "paper-test").apply { mkdirs() }
        pages.forEachIndexed { i, p ->
            File(dir, "$name-${i + 1}.png").outputStream().use { p.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        pages
    }

    @Test
    fun reportsAreDrawnInBothLanguages() = runBlocking {
        val head = Letterhead(nameAr = "د. تجريبي أحمد", nameEn = "Dr Demo Ahmed", workplaceEn = "Demo Clinic", signature = SignatureFormat.NAME)
        val dir = File(context.filesDir, "paper-test").apply { mkdirs() }
        for ((kind, lang) in listOf(ReportKind.OPERATION to "en", ReportKind.DISCHARGE to "ar", ReportKind.DISCHARGE to "en")) {
            val report = MedicalReport(
                id = "demo", patientId = "demo", kind = kind, issuedAt = "2026-01-03T10:00:00Z", language = lang, patientAge = 45, letterhead = head, signed = true,
                content = Reports.content(kind, Reports.fields(kind).associate { f ->
                    f.key to when (f.key) {
                        "date", "next_visit" -> "2026-01-02"
                        "warning_signs" -> Reports.commonWarningSigns(lang)
                        "procedure" -> "Demo sentence. ".repeat(120)
                        else -> if (lang == "ar") "نص تجريبي" else "Demo text"
                    }
                }),
            )
            val pages = paper.pages(paper.pdf(report, "Demo Patient", PrescriptionSetup(head)))
            assertTrue(pages.isNotEmpty())
            pages.forEachIndexed { i, p ->
                File(dir, "$kind-$lang-${i + 1}.png").outputStream().use { p.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    /** How many sampled points of a page area (in A5 points) satisfy [test]. */
    private fun ImageBitmap.count(x: IntRange, y: IntRange, test: (Int) -> Boolean): Int {
        val bitmap = asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val scale = bitmap.width / 420f
        return x.sumOf { px -> y.count { py -> test(bitmap.getPixel((px * scale).toInt(), (py * scale).toInt())) } }
    }

    private val teal: (Int) -> Boolean = { Color.blue(it) > Color.red(it) + 60 && Color.green(it) > Color.red(it) + 50 }
    private val pen: (Int) -> Boolean = { Color.blue(it) > Color.red(it) + 40 && Color.red(it) < 120 }

    @Test
    fun classicPaperHasLogoAndDrawnSignature() {
        val p = page("classic", PaperStyle.CLASSIC, LogoChoice.STITCHES, SignatureFormat.DRAWN).single()
        assertTrue("logo", p.count(186..234, 24..72, teal) > 500)
        assertTrue("signature", p.count(24..150, 495..560, pen) > 60)
        assertEquals("the background stays white", 0, p.count(160..260, 400..480) { it != Color.WHITE })
    }

    @Test
    fun photographedSignatureHasNoPaperAroundIt() {
        val p = page("modern-photo", PaperStyle.MODERN, LogoChoice.PULSE, SignatureFormat.PHOTO).single()
        assertTrue("signature", p.count(24..150, 495..560, pen) > 60)
        assertTrue("mostly white", p.count(24..150, 495..530) { it == Color.WHITE } > 2500)
    }

    @Test
    fun otherChoicesAndLongPrescriptions() {
        page("simple", PaperStyle.SIMPLE, LogoChoice.NONE, SignatureFormat.NAME)
        page("english", PaperStyle.CLASSIC, LogoChoice.INITIALS, SignatureFormat.NAME, language = "en")
        page("shield", PaperStyle.CLASSIC, LogoChoice.SHIELD, SignatureFormat.BLANK)
        assertTrue(page("long", PaperStyle.CLASSIC, LogoChoice.STITCHES, SignatureFormat.DRAWN, items = 12).size > 1)
    }
}
