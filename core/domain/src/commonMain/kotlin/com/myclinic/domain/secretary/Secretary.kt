package com.myclinic.domain.secretary

import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.appointment.AppointmentStatus
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.appointment.ReminderWording
import com.myclinic.domain.appointment.VisitType
import com.myclinic.domain.consult.DoctorCard
import com.myclinic.domain.record.Patient
import kotlinx.serialization.Serializable

/** A secretary working for a doctor, or asking to (database function my_secretary_links). */
@Serializable
data class SecretaryLink(
    val id: String,
    val status: String,
    val doctor: DoctorCard,
    val appointmentMinutes: Int = 20,
    val reminder: ReminderWording = ReminderWording(),
    /** False while the doctor's own account isn't approved: the diary is closed then. */
    val doctorActive: Boolean = true,
    val secretaryName: String = "",
    val secretaryPhone: String? = null,
    val secretaryEmail: String? = null,
) {
    val accepted: Boolean get() = status == ACCEPTED

    companion object {
        const val ACCEPTED = "accepted"
    }
}

/** Everything a secretary may know about a patient. The server sends nothing else. */
@Serializable
data class SecretaryPatient(
    val id: String,
    val fullName: String,
    val sex: String = "unknown",
    val ageYears: Int? = null,
    val phone: String? = null,
    val fileNumber: String? = null,
    /** False for patients the doctor only co-manages: their details belong to another doctor. */
    val canEdit: Boolean = false,
) {
    /** As the shared booking screens know patients; [Patient.ownerId] is the doctor only for their own patients. */
    fun toPatient(doctorId: String) = Patient(
        id = id, ownerId = if (canEdit) doctorId else "", fullName = fullName, ageYears = ageYears, sex = sex,
        fileNumber = fileNumber, phone = phone,
    )
}

/** A line of the doctor's diary, as the secretary sees it. */
@Serializable
data class SecretaryVisit(
    val id: String,
    val patientId: String,
    val doctorId: String,
    val startsAt: String,
    val durationMinutes: Int,
    val visitType: String = VisitType.NEW,
    val status: String = AppointmentStatus.BOOKED,
    val remindedAt: String? = null,
    val patient: SecretaryPatient,
) {
    fun toDiaryItem() = DiaryItem(
        Appointment(id, patientId, doctorId, startsAt, durationMinutes, visitType, status, remindedAt),
        patient.toPatient(doctorId),
    )
}
