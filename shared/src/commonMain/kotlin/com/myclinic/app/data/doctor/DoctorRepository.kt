package com.myclinic.app.data.doctor

import com.myclinic.domain.appointment.ReminderWording
import com.myclinic.domain.model.AccountType
import com.myclinic.domain.model.Doctor
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.validation.ProfileInput
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What stands in the way of deleting my account, and what will happen to my records. */
@Serializable
data class DeletionStatus(
    /** Must be transferred or discharged first. */
    @SerialName("active_patients") val activePatients: Int = 0,
    /** Discharged patients whose records will be kept but locked for everyone. */
    @SerialName("locked_patients") val lockedPatients: Int = 0,
    @SerialName("only_admin") val onlyAdmin: Boolean = false,
)

/** Reading and editing doctor profiles, plus the admin approval actions. */
interface DoctorRepository {
    /** The signed-in doctor's profile, or null until loaded / after sign-out. */
    val myProfile: StateFlow<Doctor?>

    suspend fun refreshMyProfile(): Result<Doctor>
    /** [facilityId] is the department for staff accounts (null for doctors). */
    suspend fun updateMyProfile(
        input: ProfileInput,
        language: String,
        accountType: AccountType,
        facilityId: String?,
        grade: String?,
    ): Result<Doctor>
    /** My usual appointment length. */
    suspend fun setAppointmentMinutes(minutes: Int): Result<Doctor>
    /** My wording of the WhatsApp reminder. */
    suspend fun setReminder(wording: ReminderWording): Result<Doctor>
    /** Whether a secretary's bookings send me a notification. */
    suspend fun setBookingAlerts(on: Boolean): Result<Doctor>
    suspend fun uploadMyPhoto(jpegBytes: ByteArray): Result<Doctor>
    suspend fun uploadMyLicenseDocument(jpegBytes: ByteArray): Result<Doctor>

    /** Short-lived links for showing private images. Null if not available. */
    suspend fun photoUrl(path: String): String?
    suspend fun licenseDocumentUrl(path: String): String?

    suspend fun deletionStatus(): Result<DeletionStatus>

    /**
     * Deletes my login and personal details for good (online only). The
     * password must have been entered just before: the server checks this.
     */
    suspend fun deleteMyAccount(): Result<Unit>

    // Admin only (the server refuses these for everyone else).
    suspend fun doctorsAwaitingVerification(): Result<List<Doctor>>
    suspend fun setVerification(doctorId: String, status: VerificationStatus, note: String?): Result<Unit>
    /** Approve or reject a doctor's requested grade. */
    suspend fun reviewGrade(doctorId: String, approve: Boolean): Result<Unit>

    fun clear()
}
