package com.myclinic.app.ui.components

import androidx.compose.runtime.Composable
import com.myclinic.app.data.export.ExportedFile

/** Opens the phone's own print screen for a PDF. */
@Composable
expect fun rememberFilePrinter(): (ExportedFile) -> Unit
