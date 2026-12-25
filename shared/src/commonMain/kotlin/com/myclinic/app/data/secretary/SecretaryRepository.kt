package com.myclinic.app.data.secretary

import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.consult.DoctorCard
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.RecordJson
import com.myclinic.domain.secretary.SecretaryLink
import com.myclinic.domain.secretary.SecretaryPatient
import com.myclinic.domain.secretary.SecretaryVisit
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.Instant
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A patient the secretary is adding. [id] is chosen by the app, so trying again can't add them twice. */
data class NewSecretaryPatient(
    val id: String,
    val fullName: String,
    val sex: String,
    val ageYears: Int?,
    val phone: String,
    val fileNumber: String,
)

/** A booking, or the new time of one. */
data class VisitTime(val startsAt: Instant, val minutes: Int, val visitType: String)

/**
 * Secretary accounts, for both sides. Everything goes through database
 * functions that check the doctor accepted this secretary and return only the
 * agreed patient details. Online only: nothing is kept on the phone.
 */
interface SecretaryRepository {
    /** The doctors I work for, or (as a doctor) my secretaries, with the requests still waiting. */
    suspend fun links(): Result<List<SecretaryLink>>
    suspend fun respond(linkId: String, accept: Boolean): Result<Unit>
    suspend fun end(linkId: String): Result<Unit>

    suspend fun findDoctors(query: String): Result<List<DoctorCard>>
    suspend fun requestDoctor(doctorId: String): Result<Unit>

    suspend fun diary(doctorId: String, from: Instant, to: Instant): Result<List<DiaryItem>>
    suspend fun findPatients(doctorId: String, query: String): Result<List<Patient>>
    suspend fun addPatient(doctorId: String, patient: NewSecretaryPatient): Result<Patient>
    suspend fun correctPatient(doctorId: String, patientId: String, fullName: String, phone: String): Result<Patient>
    suspend fun book(doctorId: String, appointmentId: String, patientId: String, time: VisitTime): Result<Unit>
    /** Moves a visit and/or changes its status; null = leave as it is. */
    suspend fun change(doctorId: String, appointmentId: String, time: VisitTime? = null, status: String? = null): Result<Unit>
    /** The reminder was opened in WhatsApp. */
    suspend fun markReminded(doctorId: String, appointmentId: String): Result<Unit>
}

class SupabaseSecretaryRepository(private val supabase: SupabaseClient) : SecretaryRepository {

    override suspend fun links() = call {
        RecordJson.decodeFromString(ListSerializer(SecretaryLink.serializer()), supabase.postgrest.rpc("my_secretary_links").data)
    }

    override suspend fun respond(linkId: String, accept: Boolean) = action("respond_secretary") {
        put("p_link_id", linkId)
        put("p_accept", accept)
    }

    override suspend fun end(linkId: String) = action("end_secretary") { put("p_link_id", linkId) }

    override suspend fun findDoctors(query: String) = call {
        RecordJson.decodeFromString(ListSerializer(DoctorCard.serializer()), rpc("secretary_find_doctors") { put("p_query", query.trim()) })
    }

    override suspend fun requestDoctor(doctorId: String) = action("secretary_request_doctor") { put("p_doctor_id", doctorId) }

    override suspend fun diary(doctorId: String, from: Instant, to: Instant) = call {
        val data = rpc("secretary_diary") {
            put("p_doctor_id", doctorId)
            put("p_from", from.toString())
            put("p_to", to.toString())
        }
        RecordJson.decodeFromString(ListSerializer(SecretaryVisit.serializer()), data).map { it.toDiaryItem() }
    }

    override suspend fun findPatients(doctorId: String, query: String) = call {
        val data = rpc("secretary_find_patients") {
            put("p_doctor_id", doctorId)
            put("p_query", query)
        }
        RecordJson.decodeFromString(ListSerializer(SecretaryPatient.serializer()), data).map { it.toPatient(doctorId) }
    }

    override suspend fun addPatient(doctorId: String, patient: NewSecretaryPatient) = call {
        val data = rpc("secretary_add_patient") {
            put("p_doctor_id", doctorId)
            put("p_id", patient.id)
            put("p_full_name", patient.fullName)
            put("p_sex", patient.sex)
            put("p_age_years", patient.ageYears)
            put("p_phone", patient.phone)
            put("p_file_number", patient.fileNumber)
        }
        RecordJson.decodeFromString(SecretaryPatient.serializer(), data).toPatient(doctorId)
    }

    override suspend fun correctPatient(doctorId: String, patientId: String, fullName: String, phone: String) = call {
        val data = rpc("secretary_update_patient") {
            put("p_doctor_id", doctorId)
            put("p_patient_id", patientId)
            put("p_full_name", fullName)
            put("p_phone", phone)
        }
        RecordJson.decodeFromString(SecretaryPatient.serializer(), data).toPatient(doctorId)
    }

    override suspend fun book(doctorId: String, appointmentId: String, patientId: String, time: VisitTime) = action("secretary_book") {
        put("p_doctor_id", doctorId)
        put("p_id", appointmentId)
        put("p_patient_id", patientId)
        putTime(time)
    }

    override suspend fun change(doctorId: String, appointmentId: String, time: VisitTime?, status: String?) =
        action("secretary_change_appointment") {
            put("p_doctor_id", doctorId)
            put("p_id", appointmentId)
            time?.let { putTime(it) }
            status?.let { put("p_status", it) }
        }

    override suspend fun markReminded(doctorId: String, appointmentId: String) = action("secretary_mark_reminded") {
        put("p_doctor_id", doctorId)
        put("p_id", appointmentId)
    }

    private fun JsonObjectBuilder.putTime(time: VisitTime) {
        put("p_starts_at", time.startsAt.toString())
        put("p_minutes", JsonPrimitive(time.minutes))
        put("p_visit_type", time.visitType)
    }

    private suspend fun rpc(name: String, build: JsonObjectBuilder.() -> Unit): String {
        val parameters: JsonObject = buildJsonObject(build)
        return supabase.postgrest.rpc(name, parameters).data
    }

    private suspend fun action(name: String, build: JsonObjectBuilder.() -> Unit): Result<Unit> = call { rpc(name, build); Unit }

    private suspend fun <T> call(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
}
