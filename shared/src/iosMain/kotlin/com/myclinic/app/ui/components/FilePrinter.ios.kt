package com.myclinic.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.myclinic.app.data.export.ExportedFile
import platform.Foundation.NSURL
import platform.UIKit.UIPrintInfo
import platform.UIKit.UIPrintInteractionController

@Composable
actual fun rememberFilePrinter(): (ExportedFile) -> Unit = remember {
    { file ->
        val printer = UIPrintInteractionController.sharedPrintController
        printer.printInfo = UIPrintInfo.printInfo().apply { setJobName("My Clinic") } // no patient name in the print queue
        printer.printingItem = NSURL.fileURLWithPath(file.path)
        printer.presentAnimated(true, completionHandler = null)
    }
}
