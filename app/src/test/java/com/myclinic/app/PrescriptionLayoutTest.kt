package com.myclinic.app

import androidx.compose.ui.graphics.ImageBitmap
import com.myclinic.app.data.prescription.PaperCanvas
import com.myclinic.app.data.prescription.PaperText
import com.myclinic.app.data.prescription.PrescriptionLayout
import com.myclinic.app.data.prescription.PrescriptionSheet
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.LogoChoice
import com.myclinic.domain.prescription.PaperDoc
import com.myclinic.domain.prescription.PaperStyle
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxText
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.report.MedicalReport
import com.myclinic.domain.report.ReportKind
import com.myclinic.domain.report.Reports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import kotlin.math.ceil

/** The printed page, checked without a phone. Also writes build/paper-preview/<name>.html to look at. */
class PrescriptionLayoutTest {
    private class Placed(val page: Int, val text: String, val x: Float, val y: Float, val w: Float, val h: Float)

    private class Recorder(private val names: Map<ImageBitmap, String>) : PaperCanvas {
        val texts = mutableListOf<Placed>()
        val images = mutableListOf<String>()
        var pages = 0
        private val html = StringBuilder()
        override fun newPage() {
            if (pages++ > 0) html.append("</div>")
            html.append("<div class=page>")
        }
        override fun textHeight(text: String, width: Float, style: PaperText): Float =
            text.split("\n").sumOf { ceil(it.length * style.size * 0.52 / width).coerceAtLeast(1.0) }.toFloat() * style.size * 1.3f
        override fun text(text: String, x: Float, y: Float, width: Float, style: PaperText) {
            val h = textHeight(text, width, style)
            texts += Placed(pages, text, x, y, width, h)
            html.append("<div dir=${if (style.rtl) "rtl" else "ltr"} style='left:${x}px;top:${y}px;width:${width}px;font:${if (style.bold) "bold" else "normal"} ${style.size}px/1.3 sans-serif;" +
                "color:${css(style.color)};text-align:${style.align.name.lowercase()}'>$text</div>")
        }
        override fun rect(x: Float, y: Float, width: Float, height: Float, color: Long) {
            html.append("<div style='left:${x}px;top:${y}px;width:${width}px;height:${height}px;background:${css(color)}'></div>")
        }
        override fun line(x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, color: Long) = rect(x1, y1 - thickness / 2, x2 - x1, thickness, color)
        override fun image(image: ImageBitmap, x: Float, y: Float, width: Float, height: Float) {
            images += names.getValue(image)
            html.append("<div style='left:${x}px;top:${y}px;width:${width}px;height:${height}px;outline:1px dashed #999;font:9px sans-serif'>${names[image]}</div>")
        }
        private fun css(c: Long) = "#" + (c and 0xFFFFFF).toString(16).padStart(6, '0')
        fun save(name: String) {
            val dir = File("build/paper-preview").apply { mkdirs() }
            File(dir, "$name.html").writeText("<meta charset=utf-8><style>body{margin:0;background:#888;display:flex;gap:10px}.page{position:relative;width:420px;height:595px;background:#fff;overflow:hidden;flex:none}.page div{position:absolute}</style>$html</div>")
        }
    }

    private fun picture(w: Int, h: Int): ImageBitmap =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageBitmap::class.java)) { p, m, a ->
            when (m.name) {
                "getWidth" -> w
                "getHeight" -> h
                "hashCode" -> System.identityHashCode(p)
                "equals" -> p === a[0]
                else -> null
            }
        } as ImageBitmap

    private val logo = picture(512, 512)
    private val symbol = picture(400, 480)
    private val signature = picture(900, 300)

    private fun rx(style: String, items: Int, language: String = "ar", signed: Boolean = true, format: String = SignatureFormat.DRAWN) = Prescription(
        id = "rx", patientId = "p", issuedAt = "2026-12-24T10:00:00Z", language = language, patientAge = 45, diagnosis = "Demo diagnosis",
        items = (1..items).map { i ->
            RxItem("Demo medicine $i 00 mg", dose = if (language == "ar") "قرص" else "1 tablet", frequency = "every_8h", timing = "after_food", duration = 5)
                .let { it.copy(instructions = RxText.instructions(it, language)) }
        },
        notes = if (language == "ar") "نصيحة تجريبية" else "Demo advice", followUpOn = "2027-01-05", signed = signed,
        letterhead = Letterhead(
            nameAr = "د. تجريبي أحمد", nameEn = "Dr Demo Ahmed", titleAr = "استشاري جراحة تجريبية", titleEn = "Demo Consultant Surgeon",
            workplaceAr = "عيادة تجريبية", workplaceEn = "Demo Clinic", address = "١ شارع تجريبي", phone = "0100 000 0000", hours = "5–9",
            style = style, logo = LogoChoice.STITCHES, signature = format,
        ),
    )

    private fun draw(rx: PaperDoc, name: String, sign: Boolean = true): Recorder {
        val r = Recorder(mapOf(logo to "logo", symbol to "rx", signature to "signature"))
        PrescriptionLayout.draw(r, PrescriptionSheet(rx, "مريض تجريبي", logo, symbol, signature.takeIf { sign }))
        r.save(name)
        return r
    }

    private fun assertNothingOverlaps(r: Recorder) {
        r.texts.forEach { t ->
            assertTrue("inside the page: ${t.text}", t.x >= 0 && t.y >= 0 && t.x + t.w <= PrescriptionLayout.PAGE_W + 0.5f && t.y + t.h <= PrescriptionLayout.PAGE_H)
        }
        r.texts.forEachIndexed { i, a ->
            r.texts.drop(i + 1).filter { it.page == a.page }.forEach { b ->
                val apart = a.x + a.w <= b.x + 0.5f || b.x + b.w <= a.x + 0.5f || a.y + a.h <= b.y + 0.5f || b.y + b.h <= a.y + 0.5f
                assertTrue("'${a.text}' and '${b.text}' overlap", apart)
            }
        }
    }

    @Test
    fun `every style fits on the page without overlaps`() {
        PaperStyle.ALL.forEach { style ->
            listOf("ar", "en").forEach { language ->
                val r = draw(rx(style, 3, language), "$style-$language")
                assertEquals(1, r.pages)
                assertNothingOverlaps(r)
                assertEquals("logo only where the style has one", style != PaperStyle.SIMPLE, "logo" in r.images)
            }
        }
    }

    @Test
    fun `a long prescription continues with every medicine once and the patient's name on each page`() {
        val r = draw(rx(PaperStyle.CLASSIC, 12), "long")
        assertTrue(r.pages > 1)
        assertNothingOverlaps(r)
        (1..12).forEach { i -> assertEquals(1, r.texts.count { it.text == "Demo medicine $i 00 mg" }) }
        assertEquals((1..r.pages).toSet(), r.texts.filter { "مريض تجريبي" in it.text }.map { it.page }.toSet())
        assertEquals("the signature is on every page", r.pages, r.images.count { it == "signature" })
    }

    @Test
    fun `the signature appears only when it was switched on`() {
        assertTrue("signature" in draw(rx(PaperStyle.CLASSIC, 1), "signed").images)
        assertFalse("signature" in draw(rx(PaperStyle.CLASSIC, 1, signed = false), "unsigned").images)
        val named = draw(rx(PaperStyle.CLASSIC, 1, format = SignatureFormat.NAME), "named", sign = false)
        assertEquals("heading and signature", 2, named.texts.count { it.text == "د. تجريبي أحمد" })
        assertNothingOverlaps(named)
    }

    @Test
    fun `a cancelled prescription says so and is not signed`() {
        val r = draw(rx(PaperStyle.CLASSIC, 2).copy(cancelledAt = "2026-12-24T11:00:00Z"), "cancelled")
        assertTrue(r.texts.any { "CANCELLED" in it.text })
        assertFalse("signature" in r.images)
        assertNothingOverlaps(r)
    }

    private fun report(kind: String, language: String, style: String, notes: String) = MedicalReport(
        id = "r", patientId = "p", kind = kind, issuedAt = "2026-01-03T10:00:00Z", language = language, patientAge = 45, signed = true,
        letterhead = rx(style, 1).letterhead,
        content = Reports.content(kind, Reports.fields(kind).associate { f ->
            f.key to when (f.key) {
                "date", "next_visit" -> "2026-01-02"
                "procedure", "instructions" -> notes
                "warning_signs" -> Reports.commonWarningSigns(language)
                else -> if (language == "ar") "نص تجريبي" else "Demo text for ${f.key}"
            }
        }),
    )

    @Test
    fun `reports fit in every style and language`() {
        PaperStyle.ALL.forEach { style ->
            assertNothingOverlaps(draw(report(ReportKind.OPERATION, "en", style, "Demo steps."), "report-$style"))
            listOf("ar", "en").forEach { assertNothingOverlaps(draw(report(ReportKind.DISCHARGE, it, style, "1. Demo\n2. Demo"), "discharge-$style-$it")) }
        }
    }

    @Test
    fun `a receipt fits in every style and language`() {
        val entry = com.myclinic.domain.fees.FeeEntry("e1234567-1", "p", paidOn = "2026-01-02", kind = "procedure", price = 1500, discount = 200, paid = 1000, method = "instapay")
        PaperStyle.ALL.forEach { style ->
            listOf("ar", "en").forEach {
                val r = draw(com.myclinic.domain.fees.Receipt(entry, it, rx(style, 1).letterhead), "receipt-$style-$it")
                assertNothingOverlaps(r)
                assertEquals(1, r.pages)
            }
        }
    }

    @Test
    fun `very long operative notes continue on further pages without losing a word`() {
        val notes = (1..260).joinToString(" ") { "Demo sentence number $it is here." } + "\n" + "x".repeat(900)
        val r = draw(report(ReportKind.OPERATION, "en", PaperStyle.CLASSIC, notes), "report-long")
        assertTrue(r.pages > 2)
        assertNothingOverlaps(r)
        (1 until r.pages).forEach { page ->
            assertTrue("page $page is filled", r.texts.filter { it.page == page && it.w > 300 && it.y < 480 }.maxOf { it.y + it.h } > 380)
        }
        val printed = r.texts.map { it.text }.filter { "Demo sentence" in it }.joinToString(" ")
        assertEquals((1..260).toList(), Regex("number (\\d+) is").findAll(printed).map { it.groupValues[1].toInt() }.toList())
        assertEquals("the patient's name on every page", (1..r.pages).toSet(), r.texts.filter { "مريض تجريبي" in it.text }.map { it.page }.toSet())
    }

    @Test
    fun `only one language in the heading still works`() {
        val base = rx(PaperStyle.CLASSIC, 2)
        assertNothingOverlaps(draw(base.copy(letterhead = Letterhead(nameEn = "Dr Demo Ahmed", titleEn = "Demo Consultant Surgeon")), "english-only"))
        assertNothingOverlaps(draw(base.copy(letterhead = Letterhead(nameAr = "د. تجريبي أحمد")), "arabic-only"))
    }
}
