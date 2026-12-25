package com.myclinic.app.data.fees

import com.myclinic.domain.fees.FeeBalance
import com.myclinic.domain.fees.FeeEntry
import com.myclinic.domain.fees.FeeLetterhead
import com.myclinic.domain.fees.FeeSettings
import com.myclinic.domain.fees.PatientFees
import com.myclinic.domain.record.RecordJson
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A payment being recorded. [id] is chosen by the app, so trying again can't record it twice. */
data class NewPayment(
    val id: String,
    val patientId: String,
    val kind: String,
    val price: Int,
    val discount: Int,
    val paid: Int,
    val method: String?,
    val appointmentId: String? = null,
    /** The line this one corrects. */
    val replacesId: String? = null,
    val reason: String? = null,
)

/**
 * A doctor's fees and payments, for the doctor and the secretaries they
 * accepted; the server decides what each may see and do. Online only, so both
 * always look at the same numbers and nothing is kept on the phone.
 */
interface FeeRepository {
    suspend fun patient(doctorId: String, patientId: String): Result<PatientFees>
    suspend fun record(doctorId: String, payment: NewPayment): Result<Unit>
    /** Cancels a line; it stays visible. */
    suspend fun void(doctorId: String, id: String, reason: String): Result<Unit>
    /** Secretaries always get today. */
    suspend fun entries(doctorId: String, from: LocalDate, to: LocalDate): Result<List<FeeEntry>>
    suspend fun letterhead(doctorId: String): Result<FeeLetterhead>

    // Only for the doctor
    suspend fun balances(): Result<List<FeeBalance>>
    suspend fun settings(): Result<FeeSettings>
    suspend fun saveSettings(settings: FeeSettings): Result<Unit>
    suspend fun savePatientPrices(patientId: String, prices: Map<String, Int>): Result<Unit>
    /** Must succeed before a spreadsheet is made. */
    suspend fun logExport(from: LocalDate, to: LocalDate): Result<Unit>
}

class SupabaseFeeRepository(private val supabase: SupabaseClient) : FeeRepository {
    override suspend fun patient(doctorId: String, patientId: String) = read("fee_patient", PatientFees.serializer()) {
        put("p_doctor_id", doctorId)
        put("p_patient_id", patientId)
    }

    override suspend fun record(doctorId: String, payment: NewPayment) = action("fee_record") {
        put("p_doctor_id", doctorId)
        put("p_id", payment.id)
        put("p_patient_id", payment.patientId)
        put("p_kind", payment.kind)
        put("p_price", payment.price)
        put("p_discount", payment.discount)
        put("p_paid", payment.paid)
        put("p_method", payment.method)
        put("p_appointment_id", payment.appointmentId)
        put("p_replaces_id", payment.replacesId)
        put("p_reason", payment.reason)
    }

    override suspend fun void(doctorId: String, id: String, reason: String) = action("fee_void") {
        put("p_doctor_id", doctorId)
        put("p_id", id)
        put("p_reason", reason)
    }

    override suspend fun entries(doctorId: String, from: LocalDate, to: LocalDate) =
        read("fee_entries", ListSerializer(FeeEntry.serializer())) {
            put("p_doctor_id", doctorId)
            put("p_from", from.toString())
            put("p_to", to.toString())
        }

    override suspend fun letterhead(doctorId: String) = read("fee_letterhead", FeeLetterhead.serializer()) { put("p_doctor_id", doctorId) }

    override suspend fun balances() = read("my_fee_balances", ListSerializer(FeeBalance.serializer())) { }

    override suspend fun settings() = read("my_fee_settings", FeeSettings.serializer()) { }

    override suspend fun saveSettings(settings: FeeSettings) = action("save_fee_settings") {
        put("p_prices", prices(settings.prices))
        put("p_secretary_discounts", settings.secretaryDiscounts)
    }

    override suspend fun savePatientPrices(patientId: String, prices: Map<String, Int>) = action("save_patient_prices") {
        put("p_patient_id", patientId)
        put("p_prices", prices(prices))
    }

    override suspend fun logExport(from: LocalDate, to: LocalDate) = action("log_fee_export") {
        put("p_from", from.toString())
        put("p_to", to.toString())
    }

    private fun prices(prices: Map<String, Int>) =
        RecordJson.encodeToJsonElement(MapSerializer(String.serializer(), Int.serializer()), prices)

    private suspend fun <T> read(name: String, serializer: KSerializer<T>, build: JsonObjectBuilder.() -> Unit): Result<T> =
        call { RecordJson.decodeFromString(serializer, supabase.postgrest.rpc(name, buildJsonObject(build)).data) }

    private suspend fun action(name: String, build: JsonObjectBuilder.() -> Unit): Result<Unit> =
        call { supabase.postgrest.rpc(name, buildJsonObject(build)); Unit }

    private suspend fun <T> call(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
}
