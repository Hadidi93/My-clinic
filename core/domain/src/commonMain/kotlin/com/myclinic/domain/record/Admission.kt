package com.myclinic.domain.record

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.Serializable

/** One stay in a hospital. No date out = still admitted. */
@Serializable
data class HospitalAdmission(
    override val id: String,
    override val patientId: String,
    val hospital: String,
    val admittedOn: String,
    val dischargedOn: String? = null,
    val reason: String? = null,
    val surgicalCaseId: String? = null,
    override val createdBy: String? = null,
    override val createdAt: String? = null,
    override val updatedAt: String? = null,
    override val deletedAt: String? = null,
) : RecordEntry {
    val isCurrent: Boolean get() = dischargedOn == null

    /** Days from the date in to the date out (or [today]); a stay within one day counts as 1. */
    fun days(today: LocalDate): Int? {
        val from = Dates.localDate(admittedOn) ?: return null
        val to = if (dischargedOn == null) today else Dates.localDate(dischargedOn) ?: return null
        return from.daysUntil(to).takeIf { it >= 0 }?.coerceAtLeast(1)
    }

    fun covers(date: LocalDate): Boolean {
        val from = Dates.localDate(admittedOn) ?: return false
        val to = Dates.localDate(dischargedOn)
        return date >= from && (to == null || date <= to)
    }
}

/** A patient who is in hospital now, for the home screen. */
data class InHospital(val patient: Patient, val admission: HospitalAdmission)

object Admissions {
    /** Longest stay first. */
    fun inHospitalNow(records: List<PatientRecord>): List<InHospital> =
        records.filterNot { it.patient.isDeleted }
            .flatMap { r -> r.admissions.filter { it.isCurrent }.map { InHospital(r.patient, it) } }
            .sortedBy { it.admission.admittedOn }

    /**
     * The same stay entered twice, or two stays at the same time. Leaving one
     * hospital and entering another on the same day is fine.
     */
    fun clash(existing: HospitalAdmission, hospital: String, admittedOn: String, dischargedOn: String?): Boolean {
        val from = Dates.localDate(admittedOn) ?: return false
        val otherFrom = Dates.localDate(existing.admittedOn) ?: return false
        if (from == otherFrom && DuplicateCheck.normalize(existing.hospital) == DuplicateCheck.normalize(hospital)) return true
        val to = Dates.localDate(dischargedOn)
        val otherTo = Dates.localDate(existing.dischargedOn)
        return (otherTo == null || from < otherTo) && (to == null || otherFrom < to)
    }
}
