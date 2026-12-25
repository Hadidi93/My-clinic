package com.myclinic.domain.report

import com.myclinic.domain.forms.Localized
import com.myclinic.domain.model.nameWithoutTitle
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.PaperDoc
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.RxText
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.HospitalAdmission
import com.myclinic.domain.record.Medication
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordEntry
import com.myclinic.domain.record.SurgicalCase
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.serialization.Serializable

@Serializable
data class ReportField(val key: String, val text: String)

/** An issued operation report or discharge summary. It can only be cancelled (and replaced), never changed. */
@Serializable
data class MedicalReport(
    override val id: String,
    override val patientId: String,
    val kind: String,
    override val issuedAt: String? = null,
    override val language: String = "en",
    override val patientAge: Int? = null,
    val surgicalCaseId: String? = null,
    val admissionId: String? = null,
    /** The cancelled report this one corrects. */
    val replacesId: String? = null,
    val content: List<ReportField> = emptyList(),
    override val letterhead: Letterhead = Letterhead(),
    override val signed: Boolean = false,
    override val cancelledAt: String? = null,
    override val cancelReason: String? = null,
    override val createdBy: String? = null,
    override val createdAt: String? = null,
    override val updatedAt: String? = null,
    override val deletedAt: String? = null,
) : RecordEntry, PaperDoc {
    override fun settled() = copy(issuedAt = issuedAt ?: createdAt, createdAt = null, updatedAt = null)
    fun text(key: String): String? = content.firstOrNull { it.key == key }?.text

    /** The operation, or the diagnosis when there was none. */
    val summary: String get() = text("operation") ?: text("diagnosis").orEmpty()
}

object ReportKind {
    const val OPERATION = "operation"
    const val DISCHARGE = "discharge"
    val LABELS: Map<String, Localized> = linkedMapOf(
        OPERATION to Localized("Operation report", "تقرير عملية"),
        DISCHARGE to Localized("Discharge summary", "ملخص خروج"),
    )
}

enum class ReportFieldType(val maxLength: Int) { LINE(300), LONG(8000), DATE(10) }

data class ReportFieldSpec(
    val key: String,
    val label: Localized,
    val type: ReportFieldType = ReportFieldType.LINE,
    val required: Boolean = false,
    /** Can be kept in a template: the same for many patients. What was found in one patient never is. */
    val reusable: Boolean = false,
)

/** A doctor's own starting text for a common operation. */
@Serializable
data class ReportTemplate(val id: String, val name: String, val kind: String, val language: String, val fields: List<ReportField>)

object Reports {
    const val MAX_TEMPLATES = 60

    private val OPERATION = listOf(
        ReportFieldSpec("hospital", Localized("Hospital", "المستشفى")),
        ReportFieldSpec("date", Localized("Date of operation", "تاريخ العملية"), ReportFieldType.DATE, required = true),
        ReportFieldSpec("diagnosis", Localized("Diagnosis", "التشخيص"), required = true, reusable = true),
        ReportFieldSpec("operation", Localized("Operation", "العملية"), required = true, reusable = true),
        ReportFieldSpec("surgeon", Localized("Surgeon", "الجراح"), required = true),
        ReportFieldSpec("assistants", Localized("Assistants", "المساعدون")),
        ReportFieldSpec("anaesthesia", Localized("Anaesthesia", "التخدير"), reusable = true),
        ReportFieldSpec("findings", Localized("Findings", "ما وُجد أثناء العملية"), ReportFieldType.LONG),
        ReportFieldSpec("procedure", Localized("Operative notes", "خطوات العملية"), ReportFieldType.LONG, required = true, reusable = true),
        ReportFieldSpec("samples", Localized("Samples sent", "العينات المرسلة"), reusable = true),
        ReportFieldSpec("drains", Localized("Drains", "الدرنقات"), reusable = true),
        ReportFieldSpec("complications", Localized("Complications", "المضاعفات"), ReportFieldType.LONG),
    )

    private val DISCHARGE = listOf(
        ReportFieldSpec("diagnosis", Localized("Diagnosis", "التشخيص"), required = true, reusable = true),
        ReportFieldSpec("operation", Localized("Operation", "العملية"), reusable = true),
        ReportFieldSpec("stay", Localized("Hospital stay", "الإقامة بالمستشفى")),
        ReportFieldSpec("condition", Localized("Condition on discharge", "الحالة عند الخروج"), required = true),
        ReportFieldSpec("medicines", Localized("Medicines", "الأدوية"), ReportFieldType.LONG),
        ReportFieldSpec("instructions", Localized("Instructions", "التعليمات"), ReportFieldType.LONG, reusable = true),
        ReportFieldSpec("warning_signs", Localized("Warning signs", "علامات الخطر"), ReportFieldType.LONG, required = true, reusable = true),
        ReportFieldSpec("next_visit", Localized("Next visit", "الزيارة القادمة"), ReportFieldType.DATE),
    )

    fun fields(kind: String): List<ReportFieldSpec> = if (kind == ReportKind.DISCHARGE) DISCHARGE else OPERATION
    fun field(kind: String, key: String): ReportFieldSpec? = fields(kind).firstOrNull { it.key == key }

    /** Which operation a new report is most likely about: the last one done. */
    fun defaultCase(record: PatientRecord): SurgicalCase? =
        record.surgicalCases.filter { it.operationDate != null }.maxByOrNull { it.operationDate.orEmpty() }
            ?: record.surgicalCases.firstOrNull { it.status == "done" }

    /** The stay an operation belongs to: linked to it, or on the same dates. */
    fun stayOf(record: PatientRecord, case: SurgicalCase): HospitalAdmission? =
        record.admissions.firstOrNull { it.surgicalCaseId == case.id }
            ?: Dates.localDate(case.operationDate)?.let { day -> record.admissions.firstOrNull { it.covers(day) } }

    /** The operation done during a stay. */
    fun caseOf(record: PatientRecord, stay: HospitalAdmission): SurgicalCase? =
        record.surgicalCases.firstOrNull { it.id == stay.surgicalCaseId }
            ?: record.surgicalCases.firstOrNull { c -> Dates.localDate(c.operationDate)?.let(stay::covers) == true }

    // ---- what the record already knows

    fun operationStart(record: PatientRecord, case: SurgicalCase?, stay: HospitalAdmission?, doctorName: String): Map<String, String> = known(
        "hospital" to stay?.hospital,
        "date" to case?.operationDate,
        "diagnosis" to (case?.diagnosis ?: record.patient.primaryDiagnosis),
        "operation" to case?.plannedOperation,
        "surgeon" to nameWithoutTitle(doctorName).takeIf { it.isNotEmpty() }?.let { "Dr. $it" },
        "procedure" to case?.operativeNotes,
        "complications" to case?.complications,
    )

    fun dischargeStart(record: PatientRecord, case: SurgicalCase?, stay: HospitalAdmission?, language: String): Map<String, String> = known(
        "diagnosis" to (case?.diagnosis ?: record.patient.primaryDiagnosis),
        "operation" to case?.plannedOperation?.let { op -> Dates.paper(case.operationDate)?.let { "$op ($it)" } ?: op },
        "stay" to stay?.let { stayText(it, language) },
    )

    private fun known(vararg parts: Pair<String, String?>): Map<String, String> =
        parts.mapNotNull { (k, v) -> v?.trim()?.takeIf { it.isNotEmpty() }?.let { k to it } }.toMap()

    /** "Demo Hospital, 01/01/2030 to 06/01/2030 (5 days)" */
    fun stayText(stay: HospitalAdmission, language: String): String {
        val ar = language == "ar"
        val from = Dates.paper(stay.admittedOn).orEmpty()
        val to = Dates.paper(stay.dischargedOn)
            ?: return if (ar) "${stay.hospital}، دخول يوم $from" else "${stay.hospital}, admitted $from"
        val days = stay.days(Dates.today())?.let { RxText.count(it, "days", language) }
        return if (ar) "${stay.hospital}، من $from إلى $to ($days)" else "${stay.hospital}, $from to $to ($days)"
    }

    /** One line per medicine, in the summary's language. */
    fun medicinesText(rx: Prescription, language: String): String = rx.items.joinToString("\n") {
        listOf(it.name, if (rx.language == language && it.instructions.isNotBlank()) it.instructions else RxText.instructions(it, language))
            .filter { part -> part.isNotBlank() }.joinToString(": ")
    }

    fun medicinesText(taking: List<Medication>): String = taking.filter { it.isCurrent }.joinToString("\n") {
        listOfNotNull(it.name, it.dose, it.frequency).filter { part -> part.isNotBlank() }.joinToString(" ")
    }

    /** General advice after an operation, to start from. The doctor checks it before issuing. */
    fun commonWarningSigns(language: String): String = if (language == "ar") {
        "راجع الطبيب أو أقرب طوارئ فورًا عند حدوث أي مما يلي:\n- ارتفاع درجة الحرارة أو رعشة\n- ألم شديد أو يزداد\n" +
            "- احمرار أو تورم أو إفرازات أو نزيف من الجرح\n- قيء مستمر أو انتفاخ بالبطن\n- صعوبة في التنفس أو ألم بالصدر\n- ألم أو تورم بالساق"
    } else {
        "See your doctor or the nearest emergency department at once if you have:\n- Fever or shivering\n- Severe or increasing pain\n" +
            "- Redness, swelling, discharge or bleeding from the wound\n- Repeated vomiting or a swollen abdomen\n" +
            "- Difficulty breathing or chest pain\n- A painful or swollen leg"
    }

    // ---- filling in and finishing

    /** New automatic texts (e.g. after a change of language) replace the old ones, but never what the doctor typed. */
    fun refill(values: Map<String, String>, before: Map<String, String>, after: Map<String, String>): Map<String, String> =
        (values.keys + after.keys).associateWith { k ->
            val typed = values[k].orEmpty()
            val changed = before[k].orEmpty() != after[k].orEmpty()
            if (changed && (typed.isBlank() || typed == before[k])) after[k].orEmpty() else typed
        }

    /** A template only fills what is still empty. */
    fun apply(template: ReportTemplate, values: Map<String, String>): Map<String, String> =
        values + template.fields.filter { values[it.key].isNullOrBlank() }.associate { it.key to it.text }

    fun templateFields(kind: String, values: Map<String, String>): List<ReportField> =
        content(kind, values).filter { field(kind, it.key)?.reusable == true }

    fun missing(kind: String, values: Map<String, String>): Set<String> =
        fields(kind).filter { it.required && values[it.key].isNullOrBlank() }.map { it.key }.toSet()

    /** The finished text in printing order, without the empty parts. Digits become 0-9; nothing else is changed. */
    fun content(kind: String, values: Map<String, String>): List<ReportField> = fields(kind).mapNotNull { f ->
        val text = values[f.key].orEmpty().normalizeDigits().lines().joinToString("\n") { it.trimEnd() }.trim()
        text.takeIf { it.isNotEmpty() }?.let { ReportField(f.key, it) }
    }

    /** As it is printed: dates written out, the rest as it is. */
    fun printed(kind: String, field: ReportField): String =
        if (field(kind, field.key)?.type == ReportFieldType.DATE) Dates.paper(field.text) ?: field.text else field.text
}
