package com.myclinic.app.ui.prescriptions

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.components.AppTextField
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.currentAppLanguage
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.components.rememberFilePrinter
import com.myclinic.app.ui.components.rememberFileSharer
import com.myclinic.app.ui.patients.formatDate
import com.myclinic.domain.report.MedicalReport
import com.myclinic.domain.report.ReportKind
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** An issued prescription or report. [onReplace]: write a corrected report. */
@Composable
fun PrescriptionScreen(onBack: () -> Unit, onReplace: (MedicalReport) -> Unit, viewModel: PrescriptionViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val share = rememberFileSharer()
    val print = rememberFilePrinter()
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(state.print, state.share) {
        state.print?.let { print(it); viewModel.onOutputHandled() }
        state.share?.let { share(it); viewModel.onOutputHandled() }
    }

    RxScaffold((state.rx as? MedicalReport)?.let { ReportKind.LABELS[it.kind]?.get(currentAppLanguage()) } ?: stringResource(Res.string.tl_prescription), onBack) {
        val rx = state.rx
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (rx == null) {
            ErrorMessage(stringResource(Res.string.rx_not_found))
            return@RxScaffold
        }
        if (rx.isCancelled) {
            MessageCard(stringResource(Res.string.rx_cancelled_on, formatDate(rx.cancelledAt).orEmpty()), rx.cancelReason)
        }
        PaperPages(state.pages)
        ErrorMessage(state.error?.message())
        if (state.canOutput) {
            PrimaryButton(stringResource(Res.string.rx_print), viewModel::print, enabled = !state.working)
            SecondaryButton(stringResource(Res.string.rx_share), viewModel::share, enabled = !state.working)
            HelpText(stringResource(if (state.isReport) Res.string.rep_share_hint else Res.string.rx_share_hint))
        } else if (!state.mine) {
            HelpText(stringResource(Res.string.rx_only_writer))
        }
        if (state.canCancel) {
            (rx as? MedicalReport)?.let { report ->
                SecondaryButton(stringResource(Res.string.rep_correct), { onReplace(report) }, enabled = !state.working)
            }
            TextButton(onClick = { asking = true }, enabled = !state.working, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (state.isReport) Res.string.rep_cancel else Res.string.rx_cancel), color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (asking) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(if (state.isReport) Res.string.rep_cancel else Res.string.rx_cancel)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(if (state.isReport) Res.string.rep_cancel_body else Res.string.rx_cancel_body))
                    AppTextField(reason, { reason = it.take(300) }, stringResource(Res.string.rx_cancel_reason))
                }
            },
            confirmButton = {
                TextButton(onClick = { asking = false; viewModel.cancel(reason) }) {
                    Text(stringResource(if (state.isReport) Res.string.rep_cancel else Res.string.rx_cancel), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(Res.string.rx_keep)) } },
        )
    }
}
