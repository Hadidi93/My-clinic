package com.myclinic.app.data.export

import androidx.compose.ui.graphics.ImageBitmap
import com.myclinic.domain.record.CsvFile
import com.myclinic.domain.record.RecordDocument
import kotlinx.datetime.LocalDate

/**
 * A file made on the phone for the share sheet (PDF of a record, research
 * ZIP). It sits in a private temporary folder that is emptied at every app start.
 */
data class ExportedFile(val path: String, val mimeType: String, val title: String)

/** One written paper for the end of the PDF: its [caption] and its page pictures. */
data class ExportPaper(val caption: String, val pages: List<ImageBitmap>)

/** Draws a record as a PDF (Android's PDF writer / iPhone's). */
interface RecordPdfWriter {
    suspend fun write(doc: RecordDocument, doctorName: String, title: String, papers: List<ExportPaper> = emptyList()): ExportedFile
    /** Removes earlier exports (at app start and before each export). */
    fun cleanUp()
}

/** Packs the research spreadsheets into one ZIP; also writes a single spreadsheet. */
interface ResearchZipWriter {
    suspend fun write(files: List<CsvFile>, today: LocalDate, title: String): ExportedFile
    /** One spreadsheet on its own. */
    suspend fun sheet(file: CsvFile, title: String): ExportedFile
}
