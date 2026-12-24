package com.myclinic.domain.record

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy

/**
 * Reads access-log rows. Entries written by the system itself (e.g. a new
 * sign-up) have no person, so some yes/no fields come back empty: those
 * read as "no" instead of failing the whole list.
 */
val AuditJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    namingStrategy = JsonNamingStrategy.SnakeCase
}

/** One line of an access log (database functions patient_access_log / admin_activity_log). */
@Serializable
data class AuditEntry(
    val id: Long,
    val occurredAt: String,
    /** view, create, update, delete, share, revoke, close, export, verify, refer, transfer, submit_result */
    val action: String,
    val tableName: String,
    val recordId: String? = null,
    val patientId: String? = null,
    val actorId: String? = null,
    val actorName: String? = null,
    val actorGrade: String? = null,
    val actorIsStaff: Boolean = false,
    val actorIsMe: Boolean = false,
    /** "consult", "staff" or "secretary" when it was done through a consult, a lab request or a secretary account. */
    val via: String? = null,
    /** For views: which section was opened. */
    val section: String? = null,
)
