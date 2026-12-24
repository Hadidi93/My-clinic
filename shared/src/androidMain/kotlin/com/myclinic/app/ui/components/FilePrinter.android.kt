package com.myclinic.app.ui.components

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.myclinic.app.data.export.ExportedFile
import java.io.File

@Composable
actual fun rememberFilePrinter(): (ExportedFile) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { file ->
            val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
            // The job name can be seen in the print queue: no patient name in it.
            manager.print(
                "My Clinic", PdfFileAdapter(File(file.path)),
                PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A5).build(),
            )
        }
    }
}

/** Hands a finished PDF to Android's print service. */
private class PdfFileAdapter(private val file: File) : PrintDocumentAdapter() {
    override fun onLayout(
        old: PrintAttributes?, new: PrintAttributes?, cancel: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?,
    ) {
        if (cancel?.isCanceled == true) callback.onLayoutCancelled()
        else callback.onLayoutFinished(
            PrintDocumentInfo.Builder("prescription.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), old != new,
        )
    }

    override fun onWrite(pages: Array<out PageRange>?, target: ParcelFileDescriptor, cancel: CancellationSignal?, callback: WriteResultCallback) {
        try {
            file.inputStream().use { input ->
                ParcelFileDescriptor.AutoCloseOutputStream(target).use { input.copyTo(it) }
            }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: java.io.IOException) {
            callback.onWriteFailed(null)
        }
    }
}
