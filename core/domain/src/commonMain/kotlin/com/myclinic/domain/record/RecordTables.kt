package com.myclinic.domain.record

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.model.RecordSection
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.report.MedicalReport
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject

/**
 * Every database table the app keeps offline, in the order they must be
 * uploaded (a patient before its entries, a surgical case before its
 * follow-ups). [section] is the Consult checkbox the table belongs to.
 */
enum class RecordTable(val tableName: String, val section: RecordSection) {
    PATIENTS("patients", RecordSection.IDENTIFIERS),
    PRESENTING_COMPLAINTS("presenting_complaints", RecordSection.PRESENTING_COMPLAINT),
    MEDICAL_CONDITIONS("medical_conditions", RecordSection.PAST_MEDICAL),
    SURGICAL_HISTORY("surgical_history", RecordSection.PAST_SURGICAL),
    MEDICATIONS("medications", RecordSection.MEDICATIONS),
    ALLERGIES("allergies", RecordSection.ALLERGIES),
    FAMILY_HISTORY("family_history", RecordSection.FAMILY_HISTORY),
    SOCIAL_HISTORY("social_history", RecordSection.SOCIAL_HISTORY),
    EXAMINATIONS("examinations", RecordSection.EXAMINATION),
    SURGICAL_CASES("surgical_cases", RecordSection.SURGICAL_CARE),
    POSTOP_FOLLOWUPS("postop_followups", RecordSection.SURGICAL_CARE),
    HOSPITAL_ADMISSIONS("hospital_admissions", RecordSection.SURGICAL_CARE),
    INVESTIGATION_REQUESTS("investigation_requests", RecordSection.INVESTIGATIONS),
    INVESTIGATION_RESULTS("investigation_results", RecordSection.INVESTIGATIONS),

    /** Photos and PDFs. Their section depends on what they belong to (results, wound photos or documents). */
    ATTACHMENTS("attachments", RecordSection.INVESTIGATIONS),

    /** Issued prescriptions: written on their own screen, locked afterwards. Not shown in consults (they can carry the diagnosis). */
    PRESCRIPTIONS("prescriptions", RecordSection.MEDICATIONS),

    /** Visits in a doctor's diary: booked on their own screen. Never part of a consult. */
    APPOINTMENTS("appointments", RecordSection.IDENTIFIERS),

    /** Issued operation reports and discharge summaries: written on their own screen, locked afterwards. */
    MEDICAL_REPORTS("medical_reports", RecordSection.SURGICAL_CARE);

    /** Kept between the patient's own doctors: a consult never includes these, whatever was shared. */
    val neverInConsults: Boolean get() = this == PRESCRIPTIONS || this == APPOINTMENTS || this == MEDICAL_REPORTS

    companion object {
        fun fromTableName(name: String): RecordTable? = entries.firstOrNull { it.tableName == name }
    }
}

/** Columns the server fills in itself; they are never uploaded. */
val SERVER_MANAGED_COLUMNS = setOf("created_at", "updated_at")

/** Removes server-managed columns before an upload. */
fun JsonObject.forUpload(): JsonObject = JsonObject(filterKeys { it !in SERVER_MANAGED_COLUMNS && it != CHANGED })

/** In a waiting change: the names of the columns that were edited. Never uploaded. */
private const val CHANGED = "_changed"

/** Notes what differs from [before], so a colleague's edit of another field isn't undone. */
fun JsonObject.notingChanges(before: JsonObject?): JsonObject {
    if (before == null) return this
    val changed = (keys + before.keys).filter { it !in SERVER_MANAGED_COLUMNS && (this[it] ?: JsonNull) != (before[it] ?: JsonNull) }
    return JsonObject(this + (CHANGED to JsonArray(changed.map(::JsonPrimitive))))
}

/** Only the edited columns; everything if that wasn't noted. */
fun JsonObject.onlyChanges(): JsonObject {
    val changed = (this[CHANGED] as? JsonArray)?.map { (it as JsonPrimitive).content } ?: return forUpload()
    return JsonObject(changed.associateWith { this[it] ?: JsonNull })
}

/** One cached row: which table it came from and its JSON as the server sends it. */
data class CachedRow(val table: RecordTable, val json: JsonObject)

/**
 * Builds a [PatientRecord] from the cached rows of one patient.
 * Rows that can't be read (e.g. from a newer app version) are skipped
 * rather than crashing the screen. Deleted entries are left out.
 */
object PatientRecordAssembler {

    fun assemble(patientJson: JsonObject, rows: List<CachedRow>): PatientRecord? {
        val patient = decode(Patient.serializer(), patientJson) ?: return null
        fun <T : RecordEntry> list(table: RecordTable, serializer: KSerializer<T>): List<T> =
            rows.asSequence()
                .filter { it.table == table }
                .mapNotNull { decode(serializer, it.json) }
                .filterNot { it.isDeleted }
                .toList()

        return PatientRecord(
            patient = patient,
            complaints = list(RecordTable.PRESENTING_COMPLAINTS, PresentingComplaint.serializer())
                .sortedByDescending { Dates.sortKey(it.recordedAt ?: it.createdAt) },
            conditions = list(RecordTable.MEDICAL_CONDITIONS, MedicalCondition.serializer()),
            surgicalHistory = list(RecordTable.SURGICAL_HISTORY, SurgicalHistoryItem.serializer())
                .sortedByDescending { Dates.sortKey(it.performedOn) },
            medications = list(RecordTable.MEDICATIONS, Medication.serializer())
                .sortedWith(compareByDescending<Medication> { it.isCurrent }.thenBy { it.name.lowercase() }),
            allergies = list(RecordTable.ALLERGIES, Allergy.serializer())
                .sortedByDescending { Severity.rank(it.severity) },
            familyHistory = list(RecordTable.FAMILY_HISTORY, FamilyHistoryItem.serializer()),
            socialHistory = list(RecordTable.SOCIAL_HISTORY, SocialHistory.serializer())
                .maxByOrNull { Dates.sortKey(it.updatedAt) },
            examinations = list(RecordTable.EXAMINATIONS, Examination.serializer())
                .sortedByDescending { Dates.sortKey(it.examinedAt ?: it.createdAt) },
            surgicalCases = list(RecordTable.SURGICAL_CASES, SurgicalCase.serializer())
                .sortedByDescending { Dates.sortKey(it.plannedDate ?: it.createdAt) },
            followups = list(RecordTable.POSTOP_FOLLOWUPS, PostopFollowup.serializer())
                .sortedByDescending { Dates.sortKey(it.visitDate) },
            investigationRequests = list(RecordTable.INVESTIGATION_REQUESTS, InvestigationRequest.serializer())
                .sortedByDescending { Dates.sortKey(it.requestedAt ?: it.createdAt) },
            investigationResults = list(RecordTable.INVESTIGATION_RESULTS, InvestigationResult.serializer())
                .sortedWith(compareByDescending<InvestigationResult> { Dates.sortKey(it.resultDate) }
                    .thenByDescending { Dates.sortKey(it.createdAt) }),
            attachments = list(RecordTable.ATTACHMENTS, Attachment.serializer())
                .sortedBy { Dates.sortKey(it.takenAt ?: it.createdAt) },
            prescriptions = list(RecordTable.PRESCRIPTIONS, Prescription.serializer())
                .sortedByDescending { Dates.sortKey(it.issuedAt ?: it.createdAt) },
            appointments = list(RecordTable.APPOINTMENTS, Appointment.serializer())
                .sortedByDescending { Dates.sortKey(it.startsAt) },
            admissions = list(RecordTable.HOSPITAL_ADMISSIONS, HospitalAdmission.serializer())
                .sortedByDescending { Dates.sortKey(it.admittedOn) },
            reports = list(RecordTable.MEDICAL_REPORTS, MedicalReport.serializer())
                .sortedByDescending { Dates.sortKey(it.issuedAt ?: it.createdAt) },
        )
    }

    fun <T> decode(serializer: KSerializer<T>, json: JsonObject): T? =
        runCatching { RecordJson.decodeFromJsonElement(serializer, json) }.getOrNull()
}

/** Allergy severity order, most dangerous first in the red banner. */
object Severity {
    val VALUES = listOf("mild", "moderate", "severe", "life_threatening")
    fun rank(value: String): Int = VALUES.indexOf(value)
}
