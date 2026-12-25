package com.myclinic.app.data.doctor

import com.myclinic.domain.appointment.ReminderWording
import com.myclinic.domain.model.AccountType
import com.myclinic.domain.model.Doctor
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.validation.ProfileInput
import com.myclinic.domain.validation.ProfileValidator
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration.Companion.minutes

class SupabaseDoctorRepository(
    private val supabase: SupabaseClient,
) : DoctorRepository {

    private val profile = MutableStateFlow<Doctor?>(null)
    override val myProfile: StateFlow<Doctor?> = profile.asStateFlow()

    private fun currentUserId(): String =
        supabase.auth.currentUserOrNull()?.id ?: throw IllegalStateException("Not signed in")

    override suspend fun refreshMyProfile(): Result<Doctor> = call {
        val doctor = supabase.from(TABLE)
            .select { filter { eq("id", currentUserId()) } }
            .decodeSingle<DoctorDto>()
            .toDomain()
        profile.value = doctor
        doctor
    }

    override suspend fun updateMyProfile(
        input: ProfileInput,
        language: String,
        accountType: AccountType,
        facilityId: String?,
        grade: String?,
    ): Result<Doctor> {
        // A secretary has no licence, specialty or hospital to check: nothing old stays behind.
        val professional = accountType != AccountType.SECRETARY
        val update = DoctorProfileUpdate(
            fullName = input.fullName.trim(),
            specialty = input.specialty.trim().takeIf { professional }.orEmpty(),
            hospital = input.hospital.trim().takeIf { professional }.orEmpty(),
            licenseNumber = ProfileValidator.cleanLicense(input.licenseNumber).takeIf { professional }.orEmpty(),
            phone = ProfileValidator.cleanPhone(input.phone),
            preferredLanguage = language,
            accountType = accountType.dbValue,
            facilityId = facilityId.takeIf { accountType == AccountType.STAFF },
            requestedGrade = grade.takeIf { accountType == AccountType.DOCTOR },
        )
        return call { supabase.from(TABLE).update(update) { filter { eq("id", currentUserId()) } } }
            .mapCatching { refreshMyProfile().getOrThrow() }
    }

    override suspend fun setAppointmentMinutes(minutes: Int) = updateMine(DoctorAppointmentUpdate(minutes))
    override suspend fun setReminder(wording: ReminderWording) = updateMine(DoctorReminderUpdate(wording))
    override suspend fun setBookingAlerts(on: Boolean) = updateMine(DoctorAlertsUpdate(on))

    private suspend inline fun <reified T : Any> updateMine(change: T): Result<Doctor> =
        call { supabase.from(TABLE).update(change) { filter { eq("id", currentUserId()) } } }
            .mapCatching { refreshMyProfile().getOrThrow() }

    override suspend fun uploadMyPhoto(jpegBytes: ByteArray): Result<Doctor> {
        return call {
            val path = "${currentUserId()}/avatar.jpg"
            supabase.storage.from(AVATARS).upload(path, jpegBytes) {
                upsert = true
                contentType = ContentType.Image.JPEG
            }
            supabase.from(TABLE).update(DoctorPhotoUpdate(path)) { filter { eq("id", currentUserId()) } }
        }.mapCatching { refreshMyProfile().getOrThrow() }
    }

    override suspend fun uploadMyLicenseDocument(jpegBytes: ByteArray): Result<Doctor> {
        return call {
            // A new file name each time, so the path changes and the database
            // sends the account back for re-verification.
            val path = "${currentUserId()}/license-${Clock.System.now().toEpochMilliseconds()}.jpg"
            supabase.storage.from(LICENSES).upload(path, jpegBytes) {
                contentType = ContentType.Image.JPEG
            }
            supabase.from(TABLE).update(DoctorLicenseDocumentUpdate(path)) { filter { eq("id", currentUserId()) } }
        }.mapCatching { refreshMyProfile().getOrThrow() }
    }

    override suspend fun photoUrl(path: String): String? =
        runCatching { supabase.storage.from(AVATARS).createSignedUrl(path, 10.minutes) }.getOrNull()

    override suspend fun licenseDocumentUrl(path: String): String? =
        runCatching { supabase.storage.from(LICENSES).createSignedUrl(path, 5.minutes) }.getOrNull()

    override suspend fun deletionStatus(): Result<DeletionStatus> = call {
        reviewJson.decodeFromString(DeletionStatus.serializer(), supabase.postgrest.rpc("my_deletion_status").data)
    }

    override suspend fun deleteMyAccount(): Result<Unit> = call {
        // Photo and licence files first: afterwards there is no account left to remove them with.
        val folder = currentUserId()
        for (bucket in listOf(AVATARS, LICENSES)) {
            val files = supabase.storage.from(bucket).list(folder).map { "$folder/${it.name}" }
            if (files.isNotEmpty()) supabase.storage.from(bucket).delete(files)
        }
        supabase.postgrest.rpc("delete_my_account")
        Unit
    }

    override suspend fun doctorsAwaitingVerification(): Result<List<Doctor>> = call {
        // New or changed accounts, and grade changes waiting for approval.
        val result = supabase.postgrest.rpc("admin_review_queue")
        reviewJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(DoctorDto.serializer()), result.data)
            .map { it.toDomain() }
    }

    override suspend fun reviewGrade(doctorId: String, approve: Boolean): Result<Unit> = call {
        supabase.postgrest.rpc("admin_review_grade", kotlinx.serialization.json.buildJsonObject {
            put("p_doctor_id", kotlinx.serialization.json.JsonPrimitive(doctorId))
            put("p_approve", kotlinx.serialization.json.JsonPrimitive(approve))
        })
        Unit
    }

    private val reviewJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    override suspend fun setVerification(doctorId: String, status: VerificationStatus, note: String?): Result<Unit> =
        call {
            supabase.postgrest.rpc(
                "admin_set_verification",
                VerificationRequest(doctorId, status.dbValue, note?.trim()?.takeIf { it.isNotEmpty() }),
            )
            Unit
        }

    override fun clear() {
        profile.value = null
    }

    private suspend fun <T> call(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    private companion object {
        const val TABLE = "doctors"
        const val AVATARS = "avatars"
        const val LICENSES = "licenses"
    }
}
