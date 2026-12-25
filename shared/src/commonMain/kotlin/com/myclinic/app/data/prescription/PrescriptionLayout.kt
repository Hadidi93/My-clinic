package com.myclinic.app.data.prescription

import androidx.compose.ui.graphics.ImageBitmap
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.LogoChoice
import com.myclinic.domain.fees.Receipt
import com.myclinic.domain.prescription.PaperDoc
import com.myclinic.domain.prescription.PaperStyle
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.record.Dates
import com.myclinic.domain.report.MedicalReport
import com.myclinic.domain.report.ReportFieldType
import com.myclinic.domain.report.ReportKind
import com.myclinic.domain.report.Reports

enum class PaperAlign { LEFT, CENTER, RIGHT }

/** Colours are 0xAARRGGBB. */
data class PaperText(val size: Float, val bold: Boolean = false, val color: Long = 0xFF17282B, val align: PaperAlign = PaperAlign.LEFT, val rtl: Boolean = false)

/** What a phone's PDF writer must be able to draw. Sizes are points on an A5 page. */
interface PaperCanvas {
    fun newPage()
    fun textHeight(text: String, width: Float, style: PaperText): Float
    fun text(text: String, x: Float, y: Float, width: Float, style: PaperText)
    fun rect(x: Float, y: Float, width: Float, height: Float, color: Long)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, color: Long)
    fun image(image: ImageBitmap, x: Float, y: Float, width: Float, height: Float)
}

/** Everything one paper (a prescription or a report) shows. [signature] is the drawn or photographed signature, if it is to be printed. */
class PrescriptionSheet(
    val doc: PaperDoc,
    val patientName: String,
    val logo: ImageBitmap?,
    val rxSymbol: ImageBitmap?,
    val signature: ImageBitmap?,
)

/**
 * The prescription paper (A5), the same on Android and iPhone. A long
 * prescription continues on further pages, each with the heading, the
 * patient's name and the signature lines; a medicine is never split.
 */
object PrescriptionLayout {
    const val PAGE_W = 420f
    const val PAGE_H = 595f
    private const val MARGIN = 24f
    private const val CONTENT_W = PAGE_W - 2 * MARGIN
    private const val TEAL = 0xFF0B6E79
    private const val PALE = 0xFFEAF5F6
    private const val INK = 0xFF17282B
    private const val GREY = 0xFF51666A
    private const val RULE = 0xFFC6D4D6
    private const val BLACK = 0xFF000000
    private const val WHITE = 0xFFFFFFFF
    private const val RED = 0xFFBA1A1A
    private const val SIGN_H = 62f
    private const val MAX_WORD = 200
    private val SENTENCE_END = setOf('.', '!', '?', '؟', ';', '؛')

    /** [split]: for long text, the part that fits in a given height and the rest (null if hardly anything fits). */
    private class Block(val height: Float, val split: (Float) -> Pair<Block, Block>? = { null }, val draw: (Float) -> Unit)

    fun draw(c: PaperCanvas, sheet: PrescriptionSheet) {
        val doc = sheet.doc
        val head = doc.letterhead
        val ar = doc.language == "ar"
        val simple = head.style == PaperStyle.SIMPLE
        val accent = if (simple) BLACK else TEAL

        // ---- the content, as blocks that stay together
        val blocks = when (doc) {
            is Prescription -> prescriptionBlocks(c, doc, simple, accent)
            is MedicalReport -> reportBlocks(c, doc, simple, accent)
            is Receipt -> receiptBlocks(c, doc, simple, accent)
            else -> emptyList()
        }

        // ---- pages
        var y = 0f
        var page = 0
        var bottom = 0f
        fun frame() {
            c.newPage()
            page++
            y = heading(c, sheet, accent)
            y = patientLine(c, sheet, y)
            if (doc.isCancelled) {
                val style = PaperText(17f, bold = true, color = RED, align = PaperAlign.CENTER)
                c.text("ملغاة — CANCELLED", MARGIN, y, CONTENT_W, style)
                y += c.textHeight("CANCELLED", CONTENT_W, style) + 6f
            }
            val title = when (doc) {
                is MedicalReport -> ReportKind.LABELS[doc.kind]?.get(doc.language)
                is Receipt -> doc.title
                else -> null
            }
            if (title != null) {
                val style = PaperText(14f, bold = true, color = accent, align = PaperAlign.CENTER, rtl = ar)
                c.text(title, MARGIN, y, CONTENT_W, style)
                y += c.textHeight(title, CONTENT_W, style) + 8f
            } else sheet.rxSymbol?.let {
                c.image(it, MARGIN, y, 30f, 36f)
                y += 44f
            }
            bottom = footer(c, sheet, accent) - SIGN_H
            signatures(c, sheet, bottom)
            bottom -= 6f
        }
        frame()
        fun nextPage() {
            val style = PaperText(9f, color = GREY, align = PaperAlign.CENTER, rtl = ar)
            c.text(if (ar) "صفحة $page، يتبع" else "Page $page, continued", MARGIN, bottom + 2f, CONTENT_W, style)
            frame()
        }
        blocks.forEach { block ->
            var b = block
            var fresh = false // a new page was just started for this block
            while (y + b.height > bottom) {
                val parts = b.split(bottom - y)
                if (parts != null) {
                    parts.first.draw(y)
                    b = parts.second
                } else if (fresh) break
                nextPage()
                fresh = true
            }
            b.draw(y)
            y += b.height
        }
        if (page > 1) {
            c.text(if (ar) "صفحة $page، الأخيرة" else "Page $page, last", MARGIN, bottom + 2f, CONTENT_W,
                PaperText(9f, color = GREY, align = PaperAlign.CENTER, rtl = ar))
        }
    }

    private fun prescriptionBlocks(c: PaperCanvas, rx: Prescription, simple: Boolean, accent: Long): List<Block> {
        val ar = rx.language == "ar"
        val start = if (ar) PaperAlign.RIGHT else PaperAlign.LEFT
        val blocks = mutableListOf<Block>()
        rx.items.forEachIndexed { i, item ->
            val name = PaperText(12.5f, bold = true, color = if (simple) BLACK else INK)
            val how = PaperText(12.5f, color = if (simple) BLACK else INK, align = start, rtl = ar)
            val numberW = 20f
            val nameH = c.textHeight(item.name, CONTENT_W - numberW, name)
            val howH = if (item.instructions.isBlank()) 0f else c.textHeight(item.instructions, CONTENT_W, how) + 3f
            blocks += Block(nameH + howH + 15f) { y ->
                c.text("${i + 1}.", MARGIN, y, numberW, name.copy(color = accent))
                c.text(item.name, MARGIN + numberW, y, CONTENT_W - numberW, name)
                if (howH > 0) c.text(item.instructions, MARGIN, y + nameH + 3f, CONTENT_W, how)
                c.line(MARGIN, y + nameH + howH + 7f, PAGE_W - MARGIN, y + nameH + howH + 7f, 0.6f, 0xFFE0E8E9)
            }
        }
        fun paragraph(text: String, bold: Boolean) {
            val style = PaperText(11.5f, bold = bold, color = if (simple) BLACK else INK, align = start, rtl = ar)
            val h = c.textHeight(text, CONTENT_W, style)
            blocks += Block(h + 8f) { y -> c.text(text, MARGIN, y, CONTENT_W, style) }
        }
        rx.notes?.takeIf { it.isNotBlank() }?.let { paragraph(it, bold = false) }
        paperDate(rx.followUpOn)?.let { paragraph("${if (ar) "الإعادة" else "Next visit"}: ${isolate(it)}", bold = true) }
        return blocks
    }

    /** Short answers next to their label, long ones below it. Long text continues on the next page between two sentences. */
    private fun reportBlocks(c: PaperCanvas, report: MedicalReport, simple: Boolean, accent: Long): List<Block> {
        val ar = report.language == "ar"
        val start = if (ar) PaperAlign.RIGHT else PaperAlign.LEFT
        val label = PaperText(10.5f, bold = true, color = accent, align = start, rtl = ar)
        val body = PaperText(11f, color = if (simple) BLACK else INK, align = start, rtl = ar)
        val labelW = 104f
        val valueW = CONTENT_W - labelW - 6f
        val blocks = mutableListOf<Block>()
        report.content.forEach { field ->
            val spec = Reports.field(report.kind, field.key)
            val name = spec?.label?.get(report.language) ?: field.key
            val text = Reports.printed(report.kind, field)
            if (spec != null && spec.type != ReportFieldType.LONG) {
                val h = maxOf(c.textHeight(name, labelW, label), c.textHeight(text, valueW, body))
                blocks += Block(h + 5f) { y ->
                    c.text(name, if (ar) PAGE_W - MARGIN - labelW else MARGIN, y, labelW, label)
                    c.text(text, if (ar) MARGIN else MARGIN + labelW + 6f, y, valueW, body)
                }
                return@forEach
            }
            val nameH = c.textHeight(name, CONTENT_W, label) + 5f
            val lines = text.lines().filter { it.isNotBlank() }
            lines.forEachIndexed { i, line ->
                val title: ((Float) -> Unit)? = if (i == 0) { y -> c.text(name, MARGIN, y + 3f, CONTENT_W, label) } else null
                blocks += textBlock(c, line.split(' ').flatMap { it.chunked(MAX_WORD) }, body, if (i == lines.lastIndex) 8f else 1f, nameH, title)
            }
        }
        return blocks
    }

    /** A receipt: label and amount on each line, then a note. */
    private fun receiptBlocks(c: PaperCanvas, receipt: Receipt, simple: Boolean, accent: Long): List<Block> {
        val ar = receipt.language == "ar"
        val start = if (ar) PaperAlign.RIGHT else PaperAlign.LEFT
        val label = PaperText(12f, bold = true, color = accent, align = start, rtl = ar)
        val value = PaperText(12f, color = if (simple) BLACK else INK, align = start, rtl = ar)
        val note = PaperText(9f, color = GREY, align = start, rtl = ar)
        val labelW = 130f
        val valueW = CONTENT_W - labelW - 6f
        return receipt.lines.map { (name, text) ->
            Block(maxOf(c.textHeight(name, labelW, label), c.textHeight(text, valueW, value)) + 9f) { y ->
                c.text(name, if (ar) PAGE_W - MARGIN - labelW else MARGIN, y, labelW, label)
                c.text(text, if (ar) MARGIN else MARGIN + labelW + 6f, y, valueW, value)
            }
        } + Block(c.textHeight(receipt.note, CONTENT_W, note) + 10f) { y -> c.text(receipt.note, MARGIN, y + 8f, CONTENT_W, note) }
    }

    /** One paragraph, under its [title] if it has one. It can continue on the next page, after a sentence where possible. */
    private fun textBlock(c: PaperCanvas, words: List<String>, style: PaperText, gap: Float, titleH: Float, title: ((Float) -> Unit)?): Block {
        val text = words.joinToString(" ")
        val top = if (title == null) 0f else titleH
        fun height(n: Int) = c.textHeight(words.take(n).joinToString(" "), CONTENT_W, style)
        return Block(
            top + height(words.size) + gap,
            split = { space ->
                val room = space - top
                if (words.size < 2 || room < 3 * height(1)) null else {
                    var low = 1
                    var high = words.size
                    while (high - low > 1) {
                        val mid = (low + high) / 2
                        if (height(mid) <= room) low = mid else high = mid
                    }
                    val end = (low downTo low * 2 / 3 + 1).firstOrNull { words[it - 1].lastOrNull() in SENTENCE_END } ?: low
                    textBlock(c, words.take(end), style, 0f, titleH, title) to textBlock(c, words.drop(end), style, gap, titleH, null)
                }
            },
        ) { y ->
            title?.invoke(y)
            c.text(text, MARGIN, y + top, CONTENT_W, style)
        }
    }

    /** Doctor's name, title, workplace and logo. Returns where the content below starts. */
    private fun heading(c: PaperCanvas, sheet: PrescriptionSheet, accent: Long): Float {
        val head = sheet.doc.letterhead
        // Shown in both languages when both are filled in.
        val arabic = listOf(head.nameAr, head.titleAr, head.workplaceAr).map { it.trim() }
        val english = listOf(head.nameEn, head.titleEn, head.workplaceEn).map { it.trim() }

        /** Up to three lines, the name in bold; returns the height used. */
        fun column(lines: List<String>, x: Float, y: Float, w: Float, align: PaperAlign, rtl: Boolean, nameSize: Float, nameColor: Long, color: Long, draw: Boolean): Float {
            var used = 0f
            lines.forEachIndexed { i, line ->
                if (line.isEmpty()) return@forEachIndexed
                val style = if (i == 0) PaperText(nameSize, true, nameColor, align, rtl) else PaperText(9.5f, false, color, align, rtl)
                if (draw) c.text(line, x, y + used, w, style)
                used += c.textHeight(line, w, style) + 1.5f
            }
            return used
        }

        val hasArabic = arabic.any { it.isNotEmpty() }
        val hasEnglish = english.any { it.isNotEmpty() }
        val hasLogo = head.logo != LogoChoice.NONE && (sheet.logo != null)

        if (head.style == PaperStyle.SIMPLE) {
            var y = MARGIN
            if (hasArabic) y += column(arabic, MARGIN, y, CONTENT_W, PaperAlign.CENTER, true, 18f, BLACK, BLACK, true)
            if (hasEnglish) y += column(english, MARGIN, y, CONTENT_W, PaperAlign.CENTER, false, if (hasArabic) 11f else 18f, BLACK, BLACK, true)
            y += 5f
            c.line(MARGIN, y, PAGE_W - MARGIN, y, 1.6f, BLACK)
            return y + 9f
        }

        val modern = head.style == PaperStyle.MODERN
        val nameColor = if (modern) WHITE else TEAL
        val color = if (modern) WHITE else INK
        val logoSize = 48f
        val logoSpace = if (hasLogo) logoSize + 16f else 0f
        val both = hasArabic && hasEnglish
        val colW = if (both) (CONTENT_W - (if (hasLogo) logoSpace else 12f)) / 2 else CONTENT_W - logoSpace
        val h = maxOf(
            column(arabic, 0f, 0f, colW, PaperAlign.RIGHT, true, 14f, nameColor, color, false),
            column(english, 0f, 0f, colW, PaperAlign.LEFT, false, 14f, nameColor, color, false),
            if (hasLogo) logoSize else 0f,
        )
        if (modern) c.rect(0f, 0f, PAGE_W, h + 32f, TEAL)
        val y = if (modern) 16f else MARGIN
        if (hasArabic) column(arabic, PAGE_W - MARGIN - colW, y, colW, PaperAlign.RIGHT, true, 14f, nameColor, color, true)
        if (hasEnglish) column(english, MARGIN, y, colW, PaperAlign.LEFT, false, 14f, nameColor, color, true)
        if (hasLogo) {
            val x = when {
                both -> (PAGE_W - logoSize) / 2
                hasArabic -> MARGIN
                else -> PAGE_W - MARGIN - logoSize
            }
            sheet.logo?.let { picture ->
                val scale = minOf(logoSize / picture.width, logoSize / picture.height)
                val w = picture.width * scale
                val ph = picture.height * scale
                c.image(picture, x + (logoSize - w) / 2, y + (h - ph) / 2, w, ph)
            }
            if (head.logo == LogoChoice.INITIALS) {
                val style = PaperText(17f, true, nameColor, PaperAlign.CENTER)
                val text = head.initials.trim().take(3)
                c.text(text, x, y + (h - c.textHeight(text, logoSize, style)) / 2, logoSize, style)
            }
        }
        if (modern) return h + 32f + 12f
        val ruleY = y + h + 8f
        c.line(MARGIN, ruleY, PAGE_W - MARGIN, ruleY, 1.5f, accent)
        c.line(MARGIN, ruleY + 3f, PAGE_W - MARGIN, ruleY + 3f, 0.6f, accent)
        return ruleY + 12f
    }

    private fun patientLine(c: PaperCanvas, sheet: PrescriptionSheet, top: Float): Float {
        val rx = sheet.doc
        val ar = rx.language == "ar"
        val modern = rx.letterhead.style == PaperStyle.MODERN
        val style = PaperText(10.5f, color = if (rx.letterhead.style == PaperStyle.SIMPLE) BLACK else INK, rtl = ar)
        val name = "${if (ar) "الاسم" else "Name"}: ${isolate(sheet.patientName)}"
        val age = rx.patientAge?.let { "${if (ar) "السن" else "Age"}: $it" }
        val date = "${if (ar) "التاريخ" else "Date"}: ${isolate(paperDate(rx.issuedAt ?: rx.createdAt).orEmpty())}"
        val diagnosis = (rx as? Prescription)?.diagnosis?.takeIf { it.isNotBlank() }?.let { "${if (ar) "التشخيص" else "Diagnosis"}: ${isolate(it)}" }

        val pad = if (modern) 8f else 0f
        val left = MARGIN + pad
        val w = CONTENT_W - 2 * pad
        val nameW = w * 0.52f
        val ageW = w * 0.17f
        val dateW = w * 0.31f
        val startAlign = if (ar) PaperAlign.RIGHT else PaperAlign.LEFT
        val endAlign = if (ar) PaperAlign.LEFT else PaperAlign.RIGHT
        val rowH = maxOf(c.textHeight(name, nameW, style), c.textHeight(date, dateW, style))
        val diagnosisH = diagnosis?.let { c.textHeight(it, w, style) + 3f } ?: 0f
        if (modern) c.rect(MARGIN, top, CONTENT_W, rowH + diagnosisH + 12f, PALE)
        val y = top + if (modern) 6f else 0f
        c.text(name, if (ar) left + w - nameW else left, y, nameW, style.copy(align = startAlign, bold = true))
        age?.let { c.text(it, if (ar) left + dateW else left + nameW, y, ageW, style.copy(align = PaperAlign.CENTER)) }
        c.text(date, if (ar) left else left + w - dateW, y, dateW, style.copy(align = endAlign))
        diagnosis?.let { c.text(it, left, y + rowH + 3f, w, style.copy(align = startAlign)) }
        val end = y + rowH + diagnosisH + 6f
        if (!modern) c.line(MARGIN, end, PAGE_W - MARGIN, end, 0.6f, RULE)
        return end + 10f
    }

    /** Address, phone and hours. Returns where the footer starts. */
    private fun footer(c: PaperCanvas, sheet: PrescriptionSheet, accent: Long): Float {
        val head = sheet.doc.letterhead
        val text = listOf(head.address.trim(), head.phone.trim(), head.hours.trim())
            .filter { it.isNotEmpty() }.joinToString(" · ") { isolate(it) }
        if (text.isEmpty()) return PAGE_H - 14f
        val style = PaperText(9f, color = if (accent == BLACK) BLACK else GREY, align = PaperAlign.CENTER, rtl = sheet.doc.language == "ar")
        val h = c.textHeight(text, CONTENT_W, style)
        val top = PAGE_H - h - 20f
        if (head.style == PaperStyle.MODERN) c.rect(0f, top, PAGE_W, PAGE_H - top, PALE)
        else c.line(MARGIN, top, PAGE_W - MARGIN, top, 0.6f, RULE)
        c.text(text, MARGIN, top + 8f, CONTENT_W, style)
        return top
    }

    private fun signatures(c: PaperCanvas, sheet: PrescriptionSheet, top: Float) {
        val rx = sheet.doc
        val ar = rx.language == "ar"
        val w = 126f
        val lineY = top + 42f
        val style = PaperText(9f, color = GREY, align = PaperAlign.CENTER, rtl = ar)
        c.line(MARGIN, lineY, MARGIN + w, lineY, 0.8f, GREY)
        c.text(if (ar) "التوقيع" else "Signature", MARGIN, lineY + 3f, w, style)
        c.line(PAGE_W - MARGIN - w, lineY, PAGE_W - MARGIN, lineY, 0.8f, GREY)
        c.text(if (ar) "الختم" else "Stamp", PAGE_W - MARGIN - w, lineY + 3f, w, style)
        if (!rx.signed || rx.isCancelled) return
        val picture = sheet.signature
        when {
            picture != null -> {
                val scale = minOf((w - 8f) / picture.width, 38f / picture.height)
                val pw = picture.width * scale
                val ph = picture.height * scale
                c.image(picture, MARGIN + (w - pw) / 2, lineY - 2f - ph, pw, ph)
            }
            rx.letterhead.signature == SignatureFormat.NAME -> {
                val name = printedName(rx.letterhead, ar)
                val nameStyle = PaperText(11f, bold = true, color = INK, align = PaperAlign.CENTER, rtl = ar)
                c.text(name, MARGIN, lineY - 3f - c.textHeight(name, w, nameStyle), w, nameStyle)
            }
        }
    }

    fun printedName(head: Letterhead, ar: Boolean): String =
        (if (ar) head.nameAr.ifBlank { head.nameEn } else head.nameEn.ifBlank { head.nameAr }).trim()

    /** 24/12/2026 */
    fun paperDate(iso: String?): String? = Dates.paper(iso)

    /** Keeps a phone number, date or name in its own reading order inside a line of the other language. */
    private fun isolate(text: String) = "\u2068$text\u2069"
}
