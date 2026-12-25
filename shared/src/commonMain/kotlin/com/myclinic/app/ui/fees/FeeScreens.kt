package com.myclinic.app.ui.fees

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.appointments.DayPicker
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
import com.myclinic.app.ui.prescriptions.ChoiceChips
import com.myclinic.app.ui.prescriptions.HelpText
import com.myclinic.app.ui.prescriptions.PaperPages
import com.myclinic.app.ui.prescriptions.RxScaffold
import com.myclinic.app.ui.prescriptions.SectionTitle
import com.myclinic.app.ui.prescriptions.SwitchRow
import com.myclinic.domain.fees.FeeEntry
import com.myclinic.domain.fees.FeeKind
import com.myclinic.domain.fees.FeeMethod
import com.myclinic.domain.fees.FeeTotals
import com.myclinic.domain.fees.Fees
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** What the payment screens can open. */
class FeeActions(
    val onPay: (patientId: String) -> Unit,
    val onCorrect: (FeeEntry) -> Unit,
    val onReceipt: (FeeEntry) -> Unit,
    val onPatient: (patientId: String) -> Unit = {},
    val onSettings: () -> Unit = {},
)

/** The doctor's payments; a secretary sees today's. */
@Composable
fun FeesScreen(onBack: () -> Unit, actions: FeeActions, viewModel: FeesViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lang = currentAppLanguage()
    val share = rememberFileSharer()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(state.share) { state.share?.let { share(it); viewModel.onShared() } }
    RxScaffold(
        stringResource(if (state.isDoctor) Res.string.fee_title else Res.string.fee_today_title), onBack,
        bottomBar = {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (state.query == null) PrimaryButton(stringResource(Res.string.fee_record), { viewModel.onQuery("") })
                else SecondaryButton(stringResource(Res.string.cancel), { viewModel.onQuery(null) })
            }
        },
    ) {
        state.query?.let { query ->
            AppTextField(query, viewModel::onQuery, stringResource(Res.string.ap_find_patient))
            ErrorMessage(state.error?.message())
            state.matches.forEach { p ->
                Card(Modifier.fillMaxWidth().clickable { viewModel.onQuery(null); actions.onPay(p.id) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(p.fullName, style = MaterialTheme.typography.titleSmall)
                        listOfNotNull(p.fileNumber, p.phone).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { HelpText(it) }
                    }
                }
            }
            return@RxScaffold
        }
        if (state.isDoctor) {
            ChoiceChips(
                listOf(FeesTab.DAY to Res.string.fee_day, FeesTab.MONTH to Res.string.fee_month, FeesTab.OWED to Res.string.fee_owed_tab)
                    .map { (t, l) -> t.name to stringResource(l) }, state.tab.name,
            ) { viewModel.onTab(FeesTab.valueOf(it)) }
            when (state.tab) {
                FeesTab.DAY -> DayPicker(state.day, viewModel::onDay, viewModel::move)
                FeesTab.MONTH -> MonthPicker(state.day.toString().take(7), viewModel::move)
                FeesTab.OWED -> HelpText(stringResource(Res.string.fee_owed_help))
            }
        }
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        ErrorMessage(state.error?.message())
        if (state.tab == FeesTab.OWED) {
            if (state.balances.isEmpty() && state.error == null) HelpText(stringResource(Res.string.fee_nobody_owes))
            state.balances.forEach { b ->
                Card(Modifier.fillMaxWidth().clickable { actions.onPatient(b.patientId) }) {
                    Row(Modifier.padding(16.dp).heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(b.patientName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        OwedText(b.owed, lang)
                    }
                }
            }
        } else {
            if (state.error == null) TotalsCard(state.totals, lang)
            if (state.entries.isEmpty() && state.error == null) HelpText(stringResource(Res.string.fee_none))
            if (state.tab == FeesTab.MONTH && state.entries.any { !it.isVoided }) {
                val title = "${stringResource(Res.string.fee_title)} ${state.day.toString().take(7)}"
                SecondaryButton(stringResource(Res.string.fee_export), { viewModel.export(lang, title) }, enabled = !state.working)
                HelpText(stringResource(Res.string.fee_export_help))
            }
            EntryList(state.entries.asReversed(), lang, showName = true, showDate = state.tab == FeesTab.MONTH, enabled = !state.working,
                state::canCorrect, actions, viewModel::void)
        }
        if (state.isDoctor) {
            TextButton(onClick = actions.onSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.fee_settings)) }
        }
    }
}

@Composable
private fun MonthPicker(month: String, onMove: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onMove(-1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(Res.string.fee_previous_month))
        }
        Text("${month.takeLast(2)} / ${month.take(4)}", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f))
        IconButton(onClick = { onMove(1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(Res.string.fee_next_month))
        }
    }
}

@Composable
private fun AmountRow(label: String, amount: String, strong: Boolean = false) {
    val style = if (strong) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = style, modifier = Modifier.weight(1f))
        Text(amount, style = style)
    }
}

@Composable
private fun TotalsCard(t: FeeTotals, lang: String) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AmountRow(stringResource(Res.string.fee_received), Fees.money(t.collected, lang), strong = true)
            t.byMethod.forEach { (m, n) -> AmountRow(FeeMethod.LABELS[m]?.get(lang).orEmpty(), Fees.money(n, lang)) }
            Text(stringResource(Res.string.fee_visits, t.visits), style = MaterialTheme.typography.bodyMedium)
            AmountRow(stringResource(Res.string.fee_charged), Fees.money(t.charged, lang))
            if (t.discounts > 0) AmountRow(stringResource(Res.string.fee_discounts), Fees.money(t.discounts, lang))
            if (t.unpaid > 0) AmountRow(stringResource(Res.string.fee_unpaid), Fees.money(t.unpaid, lang))
        }
    }
}

/** "Owes 150" in red, or "Paid in advance". */
@Composable
private fun OwedText(owed: Long, lang: String) {
    when {
        owed > 0 -> Text(stringResource(Res.string.fee_owes, Fees.money(owed, lang)), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        owed < 0 -> Text(stringResource(Res.string.fee_advance, Fees.money(-owed, lang)), style = MaterialTheme.typography.titleMedium)
        else -> Text(stringResource(Res.string.fee_settled), style = MaterialTheme.typography.titleMedium)
    }
}

/** Payment lines; tapping one shows what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryList(
    entries: List<FeeEntry>, lang: String, showName: Boolean, showDate: Boolean, enabled: Boolean,
    canCorrect: (FeeEntry) -> Boolean, actions: FeeActions, onVoid: (FeeEntry, String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf<FeeEntry?>(null) }
    entries.forEach { e ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clickable { open = if (open == e.id) null else e.id }.padding(16.dp)) {
                val struck = if (e.isVoided) TextDecoration.LineThrough else null
                if (showName) Text(e.patientName, style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(Res.string.fee_paid_line, Fees.money(e.paid, lang)) + e.method?.let { " · " + FeeMethod.LABELS[it]?.get(lang) }.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, textDecoration = struck,
                )
                HelpText(listOfNotNull(
                    if (showDate) formatDate(e.paidOn) else null, FeeKind.LABELS[e.kind]?.get(lang),
                    if (e.isBalance) null else "${stringResource(Res.string.fee_price)} ${Fees.money(e.price, lang)}",
                    if (e.discount > 0) "${stringResource(Res.string.fee_discount)} ${Fees.money(e.discount, lang)}" else null,
                ).joinToString(" · "))
                if (e.isVoided) {
                    Text(listOfNotNull(stringResource(Res.string.fee_voided), e.voidReason).joinToString(": "), color = MaterialTheme.colorScheme.error)
                } else if (e.rest > 0) {
                    Text(stringResource(Res.string.fee_rest, Fees.money(e.rest, lang)), color = MaterialTheme.colorScheme.error)
                }
                if (open == e.id) {
                    if (e.recordedBy.isNotEmpty()) HelpText(stringResource(Res.string.fee_by, e.recordedBy))
                    FlowRow {
                        if (!e.isVoided && e.paid > 0) SmallButton(stringResource(Res.string.fee_receipt), enabled) { actions.onReceipt(e) }
                        if (canCorrect(e)) {
                            SmallButton(stringResource(Res.string.fee_correct), enabled) { actions.onCorrect(e) }
                            SmallButton(stringResource(Res.string.fee_void), enabled) { asking = e }
                        }
                    }
                }
            }
        }
    }
    asking?.let { e ->
        var reason by remember(e.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(Res.string.fee_void_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(Res.string.fee_void_body))
                    AppTextField(reason, { reason = it.take(300) }, stringResource(Res.string.fee_reason))
                }
            },
            confirmButton = {
                TextButton(onClick = { asking = null; onVoid(e, reason) }) { Text(stringResource(Res.string.fee_void), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(Res.string.fee_keep)) } },
        )
    }
}

@Composable
private fun SmallButton(text: String, enabled: Boolean, onClick: () -> Unit) =
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text(text) }

/** Recording a payment, or correcting one. */
@Composable
fun PaymentScreen(onClose: () -> Unit, onReceipt: (FeeEntry) -> Unit, viewModel: PaymentViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lang = currentAppLanguage()
    RxScaffold(stringResource(if (state.old != null) Res.string.fee_correct else Res.string.fee_record), onClose) {
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        val fees = state.fees
        if (fees == null) {
            ErrorMessage(state.error?.message())
            SecondaryButton(stringResource(Res.string.retry), viewModel::load)
            return@RxScaffold
        }
        Text(fees.patientName, style = MaterialTheme.typography.titleLarge)
        state.saved?.let { e ->
            MessageCard(
                stringResource(Res.string.fee_saved), stringResource(Res.string.fee_paid_line, Fees.money(e.paid, lang)),
                container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            if (e.paid > 0) SecondaryButton(stringResource(Res.string.fee_receipt), { onReceipt(e) })
            PrimaryButton(stringResource(Res.string.fee_done), onClose)
            return@RxScaffold
        }
        if (state.owedBefore != 0L) OwedText(state.owedBefore, lang)
        if (state.alreadyToday.isNotEmpty()) {
            MessageCard(
                stringResource(Res.string.fee_already),
                state.alreadyToday.joinToString("\n") { "${FeeKind.LABELS[it.kind]?.get(lang)}: ${Fees.money(it.paid, lang)}" },
                container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        state.old?.let { HelpText(stringResource(Res.string.fee_correct_help, formatDate(it.paidOn).orEmpty())) }

        SectionTitle(stringResource(Res.string.fee_for))
        ChoiceChips(FeeKind.LABELS.filterKeys { it != FeeKind.BALANCE || state.owedBefore > 0 || state.isBalance }.map { (k, l) -> k to l.get(lang) },
            state.kind, viewModel::onKind)
        val wrong = stringResource(Res.string.fee_amount_wrong)
        if (!state.isBalance) {
            AppTextField(state.price, viewModel::onPrice, stringResource(Res.string.fee_price), keyboardType = KeyboardType.Number, enabled = !state.priceLocked,
                error = if (state.showErrors && state.priceValue == null) wrong else null,
                supportingText = if (state.priceLocked) stringResource(Res.string.fee_price_locked) else null)
            if (state.mayDiscount) {
                AppTextField(state.discount, viewModel::onDiscount, stringResource(Res.string.fee_discount), keyboardType = KeyboardType.Number,
                    error = when {
                        !state.showErrors -> null
                        state.discountValue == null -> wrong
                        state.priceValue != null && state.due == null -> stringResource(Res.string.fee_discount_wrong)
                        else -> null
                    })
            }
        }
        AppTextField(state.paid, viewModel::onPaid, stringResource(Res.string.fee_paid_now), keyboardType = KeyboardType.Number,
            error = when {
                !state.showErrors -> null
                state.paidValue == null -> wrong
                state.nothing -> stringResource(Res.string.fee_nothing)
                else -> null
            })
        if ((state.paidValue ?: 0) > 0) ChoiceChips(FeeMethod.LABELS.map { (k, l) -> k to l.get(lang) }, state.method, viewModel::onMethod)
        state.owedAfter?.let { left ->
            if (left > 0) Text(stringResource(Res.string.fee_after, Fees.money(left, lang)), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.titleMedium)
            if (left < 0) MessageCard(stringResource(Res.string.fee_too_much, Fees.money(-left, lang)))
        }
        if (state.old != null) AppTextField(state.reason, viewModel::onReason, stringResource(Res.string.fee_reason))
        ErrorMessage(state.error?.message())
        PrimaryButton(stringResource(Res.string.save), viewModel::save, loading = state.saving)
    }
}

@Composable
fun ReceiptScreen(onBack: () -> Unit, viewModel: ReceiptViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val share = rememberFileSharer()
    val print = rememberFilePrinter()
    LaunchedEffect(state.print, state.share) {
        state.print?.let { print(it); viewModel.onOutputHandled() }
        state.share?.let { share(it); viewModel.onOutputHandled() }
    }
    RxScaffold(stringResource(Res.string.fee_receipt), onBack) {
        ChoiceChips(listOf("ar" to "العربية", "en" to "English"), state.language, viewModel::onLanguage)
        ErrorMessage(state.error?.message())
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (state.pages.isEmpty()) {
            SecondaryButton(stringResource(Res.string.retry), viewModel::load)
            return@RxScaffold
        }
        PaperPages(state.pages)
        PrimaryButton(stringResource(Res.string.rx_print), viewModel::print, enabled = !state.working)
        SecondaryButton(stringResource(Res.string.rx_share), viewModel::share, enabled = !state.working)
        HelpText(stringResource(Res.string.fee_receipt_help))
    }
}

@Composable
private fun PriceFields(form: PriceForm, lang: String, usual: Map<String, Int>?, onPrice: (String, String) -> Unit) {
    FeeKind.PRICED.forEach { kind ->
        AppTextField(
            form.texts[kind].orEmpty(), { onPrice(kind, it) }, FeeKind.LABELS[kind]?.get(lang).orEmpty(), keyboardType = KeyboardType.Number,
            error = if (form.showErrors && form.wrong(kind)) stringResource(Res.string.fee_amount_wrong) else null,
            supportingText = usual?.get(kind)?.let { stringResource(Res.string.fee_now, Fees.money(it, lang)) },
        )
    }
}

/** The doctor's usual prices. */
@Composable
fun FeeSettingsScreen(onBack: () -> Unit, viewModel: FeeSettingsViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    RxScaffold(stringResource(Res.string.fee_settings), onBack) {
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (!state.loaded) {
            ErrorMessage(state.error?.message())
            SecondaryButton(stringResource(Res.string.retry), viewModel::load)
            return@RxScaffold
        }
        HelpText(stringResource(Res.string.fee_settings_help))
        PriceFields(state.form, currentAppLanguage(), null, viewModel::onPrice)
        SwitchRow(stringResource(Res.string.fee_secretary_discounts), state.secretaryDiscounts, viewModel::onSecretaryDiscounts,
            help = stringResource(Res.string.fee_secretary_discounts_help))
        ErrorMessage(state.error?.message())
        if (state.form.saved) HelpText(stringResource(Res.string.fee_prices_saved))
        PrimaryButton(stringResource(Res.string.save), viewModel::save, loading = state.form.saving)
    }
}

/** One patient's payments, for the doctor. */
@Composable
fun PatientFeesScreen(onBack: () -> Unit, actions: FeeActions, viewModel: PatientFeesViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lang = currentAppLanguage()
    var special by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    RxScaffold(stringResource(Res.string.fee_title), onBack) {
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        ErrorMessage(state.error?.message())
        val fees = state.fees
        if (fees == null) {
            SecondaryButton(stringResource(Res.string.retry), viewModel::refresh)
            return@RxScaffold
        }
        Text(fees.patientName, style = MaterialTheme.typography.titleLarge)
        OwedText(fees.owed, lang)
        PrimaryButton(stringResource(Res.string.fee_record), { actions.onPay(viewModel.patientId) })
        if (fees.entries.isEmpty()) HelpText(stringResource(Res.string.fee_none))
        EntryList(fees.entries, lang, showName = false, showDate = true, enabled = !state.working, { !it.isVoided }, actions, viewModel::void)
        TextButton(onClick = { special = !special }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.fee_special)) }
        if (special) {
            HelpText(stringResource(Res.string.fee_special_help))
            PriceFields(state.form, lang, fees.prices, viewModel::onPrice)
            if (state.form.saved) HelpText(stringResource(Res.string.fee_prices_saved))
            SecondaryButton(stringResource(Res.string.save), viewModel::savePrices, enabled = !state.form.saving)
        }
    }
}
