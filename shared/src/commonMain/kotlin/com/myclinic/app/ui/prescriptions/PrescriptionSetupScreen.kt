package com.myclinic.app.ui.prescriptions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.data.prescription.PaperPictures
import com.myclinic.app.ui.components.AppTextField
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.PlatformBackHandler
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.message
import com.myclinic.app.ui.files.rememberPhotoPicker
import com.myclinic.domain.prescription.LogoChoice
import com.myclinic.domain.prescription.PaperStyle
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** My prescription paper: heading, look, signature, templates and medicine list. */
@Composable
fun PrescriptionSetupScreen(onBack: () -> Unit, viewModel: PrescriptionSetupViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var askLeave by remember { mutableStateOf(false) }
    var drawing by remember { mutableStateOf(false) }
    val pickLogo = rememberPhotoPicker(maxDimension = 512, quality = 85, onPicked = viewModel::onLogoPicked)
    val pickSignature = rememberPhotoPicker(maxDimension = 1000, quality = 85, onPicked = viewModel::onSignaturePicked)
    val back = {
        when {
            state.sample != null -> viewModel.closeSample()
            state.unsaved -> askLeave = true
            else -> onBack()
        }
    }
    PlatformBackHandler(onBack = back)

    state.sample?.let { pages ->
        RxScaffold(stringResource(Res.string.rx_sample), back) { PaperPages(pages) }
        return
    }

    RxScaffold(stringResource(Res.string.rx_setup_title), back) {
        val setup = state.setup
        if (state.loading) {
            FullScreenLoading()
            return@RxScaffold
        }
        if (setup == null) {
            ErrorMessage(state.error?.message())
            PrimaryButton(stringResource(Res.string.retry), viewModel::load)
            return@RxScaffold
        }
        val head = setup.letterhead

        // ---- heading
        SectionTitle(stringResource(Res.string.rx_heading_section))
        HelpText(stringResource(Res.string.rx_heading_help))
        val nameError = if (state.showErrors && !head.isReady) stringResource(Res.string.rx_name_missing) else null
        AppTextField(head.nameAr, { v -> viewModel.onHead { it.copy(nameAr = v.take(80)) } }, stringResource(Res.string.rx_name_ar), error = nameError)
        AppTextField(head.titleAr, { v -> viewModel.onHead { it.copy(titleAr = v.take(120)) } }, stringResource(Res.string.rx_job_ar))
        AppTextField(head.workplaceAr, { v -> viewModel.onHead { it.copy(workplaceAr = v.take(120)) } }, stringResource(Res.string.rx_work_ar))
        AppTextField(head.nameEn, { v -> viewModel.onHead { it.copy(nameEn = v.take(80)) } }, stringResource(Res.string.rx_name_en), error = nameError)
        AppTextField(head.titleEn, { v -> viewModel.onHead { it.copy(titleEn = v.take(120)) } }, stringResource(Res.string.rx_job_en))
        AppTextField(head.workplaceEn, { v -> viewModel.onHead { it.copy(workplaceEn = v.take(120)) } }, stringResource(Res.string.rx_work_en))
        AppTextField(head.address, { v -> viewModel.onHead { it.copy(address = v.take(160)) } }, stringResource(Res.string.rx_address))
        AppTextField(head.phone, { v -> viewModel.onHead { it.copy(phone = v.take(60)) } }, stringResource(Res.string.rx_phone), keyboardType = KeyboardType.Phone)
        AppTextField(head.hours, { v -> viewModel.onHead { it.copy(hours = v.take(100)) } }, stringResource(Res.string.rx_hours))

        // ---- look
        SectionTitle(stringResource(Res.string.rx_style))
        ChoiceChips(
            listOf(
                PaperStyle.CLASSIC to stringResource(Res.string.rx_style_classic),
                PaperStyle.MODERN to stringResource(Res.string.rx_style_modern),
                PaperStyle.SIMPLE to stringResource(Res.string.rx_style_simple),
            ), head.style,
        ) { v -> viewModel.onHead { it.copy(style = v) } }

        SectionTitle(stringResource(Res.string.rx_logo))
        if (head.style == PaperStyle.SIMPLE) {
            HelpText(stringResource(Res.string.rx_simple_no_logo))
        } else {
            ChoiceChips(
                listOf(
                    LogoChoice.STITCHES to stringResource(Res.string.rx_logo_stitches),
                    LogoChoice.PULSE to stringResource(Res.string.rx_logo_pulse),
                    LogoChoice.INITIALS to stringResource(Res.string.rx_logo_initials),
                    LogoChoice.SHIELD to stringResource(Res.string.rx_logo_shield),
                    LogoChoice.PHOTO to stringResource(Res.string.rx_logo_photo),
                    LogoChoice.NONE to stringResource(Res.string.rx_logo_none),
                ), head.logo,
            ) { v -> viewModel.onHead { it.copy(logo = v) } }
            val teal = Color(0xFF0B6E79)
            remember(head.logo) { PaperPictures.logo(head.logo, teal, Color.White) }?.let {
                Image(it, contentDescription = null, modifier = Modifier.height(64.dp))
            }
            if (head.logo == LogoChoice.INITIALS) {
                AppTextField(head.initials, { v -> viewModel.onHead { it.copy(initials = v.take(3)) } }, stringResource(Res.string.rx_initials))
            }
            if (head.logo == LogoChoice.PHOTO) SecondaryButton(stringResource(Res.string.rx_choose_picture), pickLogo)
        }

        SectionTitle(stringResource(Res.string.rx_language))
        ChoiceChips(
            listOf("ar" to stringResource(Res.string.language_arabic), "en" to stringResource(Res.string.language_english)), head.language,
        ) { v -> viewModel.onHead { it.copy(language = v) } }
        SwitchRow(
            stringResource(Res.string.rx_show_diagnosis_default), head.showDiagnosis,
            { v -> viewModel.onHead { it.copy(showDiagnosis = v) } }, help = stringResource(Res.string.rx_show_diagnosis_help),
        )

        // ---- signature
        SectionTitle(stringResource(Res.string.rx_signature))
        ChoiceChips(
            listOf(
                SignatureFormat.BLANK to stringResource(Res.string.rx_sign_blank),
                SignatureFormat.DRAWN to stringResource(Res.string.rx_sign_drawn),
                SignatureFormat.PHOTO to stringResource(Res.string.rx_sign_photo),
                SignatureFormat.NAME to stringResource(Res.string.rx_sign_name),
            ), head.signature,
        ) { v -> viewModel.onHead { it.copy(signature = v) } }
        when (head.signature) {
            SignatureFormat.BLANK -> HelpText(stringResource(Res.string.rx_sign_blank_help))
            SignatureFormat.DRAWN -> SecondaryButton(
                stringResource(if (setup.signatureDrawing.isEmpty()) Res.string.rx_sign_draw else Res.string.rx_sign_draw_again),
                { drawing = true },
            )
            SignatureFormat.PHOTO -> {
                HelpText(stringResource(Res.string.rx_sign_photo_help))
                SecondaryButton(stringResource(Res.string.rx_sign_pick), pickSignature)
                if (state.signatureFailed) ErrorMessage(stringResource(Res.string.rx_sign_photo_failed))
            }
        }
        state.signature?.let {
            Image(
                it, contentDescription = stringResource(Res.string.rx_signature), contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().height(96.dp).background(Color.White).padding(8.dp),
            )
        }
        if (state.showErrors && head.signature != SignatureFormat.BLANK && !setup.canSign && head.isReady) {
            ErrorMessage(stringResource(if (head.signature == SignatureFormat.PHOTO) Res.string.rx_sign_pick else Res.string.rx_sign_draw))
        }
        if (setup.signatureDrawing.isNotEmpty() || setup.signaturePhoto != null) {
            TextButton(onClick = viewModel::removeSignature, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(Res.string.rx_sign_remove), color = MaterialTheme.colorScheme.error)
            }
        }
        if (head.signature != SignatureFormat.BLANK) HelpText(stringResource(Res.string.rx_sign_private))

        ErrorMessage(state.error?.message())
        if (nameError != null) ErrorMessage(nameError)
        if (state.saved) {
            MessageCard(
                stringResource(Res.string.rx_saved),
                container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        PrimaryButton(stringResource(Res.string.save), viewModel::save, loading = state.working)
        SecondaryButton(stringResource(Res.string.rx_sample), viewModel::sample, enabled = !state.working)

        // ---- lists
        if (setup.templates.isNotEmpty()) {
            SectionTitle(stringResource(Res.string.rx_templates))
            setup.templates.forEach { t ->
                ListRow(t.name, t.items.joinToString(", ") { it.name }) { viewModel.deleteTemplate(t.id) }
            }
        }
        if (setup.reportTemplates.isNotEmpty()) {
            SectionTitle(stringResource(Res.string.rep_templates))
            setup.reportTemplates.forEach { t ->
                ListRow(t.name, com.myclinic.domain.report.ReportKind.LABELS[t.kind]?.get(com.myclinic.app.ui.components.currentAppLanguage())) {
                    viewModel.deleteReportTemplate(t.id)
                }
            }
        }
        if (setup.hospitals.isNotEmpty()) {
            SectionTitle(stringResource(Res.string.rep_hospitals))
            setup.hospitals.forEach { h -> ListRow(h, null) { viewModel.deleteHospital(h) } }
        }
        if (setup.medicines.isNotEmpty()) {
            SectionTitle(stringResource(Res.string.rx_medicine_list))
            setup.medicines.forEach { m -> ListRow(m.name, null) { viewModel.deleteMedicine(m.name) } }
        }
    }

    if (drawing) SignaturePad(onDone = { drawing = false; viewModel.onDrawn(it) }, onDismiss = { drawing = false })
    if (askLeave) {
        AskDialog(
            stringResource(Res.string.rx_unsaved_title), stringResource(Res.string.rx_unsaved_body),
            stringResource(Res.string.rx_leave), stringResource(Res.string.cancel),
            onYes = { askLeave = false; onBack() }, onNo = { askLeave = false },
        )
    }
}

@Composable
private fun ListRow(title: String, detail: String?, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            detail?.let { HelpText(it) }
        }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Close, contentDescription = stringResource(Res.string.rx_delete_item, title)) }
    }
}

/** A white box to sign in with a finger or pen. Gives back strokes as x, y pairs from 0 to 1. */
@Composable
private fun SignaturePad(onDone: (List<List<Float>>) -> Unit, onDismiss: () -> Unit) {
    val strokes = remember { mutableStateListOf<List<Float>>() }
    var current by remember { mutableStateOf(emptyList<Float>()) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Res.string.rx_sign_here), style = MaterialTheme.typography.titleMedium)
                Canvas(
                    Modifier.fillMaxWidth().aspectRatio(PaperPictures.PAD_RATIO).background(Color.White)
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .pointerInput(Unit) {
                            fun point(p: Offset) = listOf(p.x / size.width, p.y / size.height)
                                .map { (it.coerceIn(0f, 1f) * 1000).toInt() / 1000f }
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                current = point(down.position)
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                    val next = point(change.position)
                                    if (next != current.takeLast(2) && current.size < MAX_POINTS) current = current + next
                                }
                                if (strokes.size < MAX_STROKES) strokes += current
                                current = emptyList()
                            }
                        },
                ) {
                    val ink = Color(0xFF10245A)
                    (strokes + listOf(current)).forEach { s ->
                        val points = (0 until s.size / 2).map { Offset(s[it * 2] * size.width, s[it * 2 + 1] * size.height) }
                        val width = size.height * 0.03f
                        if (points.size == 1) drawCircle(ink, width / 2, points[0])
                        points.zipWithNext { a, b -> drawLine(ink, a, b, width, StrokeCap.Round) }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) }
                    TextButton(onClick = { strokes.clear() }) { Text(stringResource(Res.string.rx_sign_clear)) }
                    TextButton(onClick = { onDone(strokes.toList()) }, enabled = strokes.isNotEmpty()) { Text(stringResource(Res.string.done)) }
                }
            }
        }
    }
}

/** Keeps a drawing well inside the size the database accepts. */
private const val MAX_POINTS = 600
private const val MAX_STROKES = 20
