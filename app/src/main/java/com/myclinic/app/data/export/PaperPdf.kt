package com.myclinic.app.data.export

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.myclinic.app.data.prescription.PaperAlign
import com.myclinic.app.data.prescription.PaperCanvas
import com.myclinic.app.data.prescription.PaperPdfWriter
import com.myclinic.app.data.prescription.PaperText
import com.myclinic.app.data.prescription.PrescriptionLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.ceil

/** Android's A5 PDF writer for prescriptions. */
class AndroidPaperPdfWriter(private val context: Context) : PaperPdfWriter {

    override suspend fun render(draw: (PaperCanvas) -> Unit): ByteArray = withContext(Dispatchers.Default) {
        val pdf = PdfDocument()
        try {
            val pages = Pages(pdf)
            draw(pages)
            pages.finish()
            ByteArrayOutputStream().also { pdf.writeTo(it) }.toByteArray()
        } finally {
            pdf.close()
        }
    }

    override suspend fun save(bytes: ByteArray, title: String): ExportedFile = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.pdf")
        file.writeBytes(bytes)
        ExportedFile(file.absolutePath, "application/pdf", title)
    }

    private class Pages(private val pdf: PdfDocument) : PaperCanvas {
        private var page: PdfDocument.Page? = null
        private var number = 0
        private val canvas: Canvas get() = checkNotNull(page).canvas

        fun finish() {
            page?.let(pdf::finishPage)
            page = null
        }

        override fun newPage() {
            finish()
            number++
            page = pdf.startPage(
                PdfDocument.PageInfo.Builder(PrescriptionLayout.PAGE_W.toInt(), PrescriptionLayout.PAGE_H.toInt(), number).create(),
            )
        }

        private fun layout(text: String, width: Float, style: PaperText): StaticLayout {
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                textSize = style.size
                color = style.color.toInt()
                typeface = if (style.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            // NORMAL is the side the text starts on: right for Arabic.
            val align = when (style.align) {
                PaperAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                PaperAlign.LEFT -> if (style.rtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
                PaperAlign.RIGHT -> if (style.rtl) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
            }
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, ceil(width).toInt())
                .setAlignment(align)
                .setTextDirection(if (style.rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
                .build()
        }

        override fun textHeight(text: String, width: Float, style: PaperText): Float = layout(text, width, style).height.toFloat()

        override fun text(text: String, x: Float, y: Float, width: Float, style: PaperText) {
            canvas.save()
            canvas.translate(x, y)
            layout(text, width, style).draw(canvas)
            canvas.restore()
        }

        override fun rect(x: Float, y: Float, width: Float, height: Float, color: Long) {
            canvas.drawRect(x, y, x + width, y + height, Paint().apply { this.color = color.toInt() })
        }

        override fun line(x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, color: Long) {
            canvas.drawLine(x1, y1, x2, y2, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toInt(); strokeWidth = thickness })
        }

        override fun image(image: ImageBitmap, x: Float, y: Float, width: Float, height: Float) {
            canvas.drawBitmap(image.asAndroidBitmap(), null, RectF(x, y, x + width, y + height),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
    }
}
