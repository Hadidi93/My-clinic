package com.myclinic.app.data.prescription

import com.myclinic.app.data.local.LocalDao
import com.myclinic.app.data.local.SyncMetaEntity
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.record.RecordJson
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** My own prescription paper, templates, medicine list and signature. Works offline once loaded. */
interface PrescriptionSetupRepository {
    /** The newest version: from the server when online, otherwise the encrypted copy on this phone. */
    suspend fun load(): Result<PrescriptionSetup>

    /** Saved on this phone at once and uploaded now, or with the next sync when offline. */
    suspend fun save(change: (PrescriptionSetup) -> PrescriptionSetup): Result<PrescriptionSetup>

    /** Uploads a change made offline (called by the sync). */
    suspend fun pushPending()

    suspend fun hasPending(): Boolean
}

class SupabasePrescriptionSetupRepository(
    private val supabase: SupabaseClient,
    private val dao: LocalDao,
) : PrescriptionSetupRepository {
    private val mutex = Mutex()

    private fun userId(): String = supabase.auth.currentUserOrNull()?.id ?: error("Not signed in")

    override suspend fun load(): Result<PrescriptionSetup> = call {
        mutex.withLock {
            val uid = userId()
            val local = local(uid)
            try {
                if (pending(uid)) {
                    push(uid)
                    requireNotNull(local)
                } else {
                    val rows = RecordJson.parseToJsonElement(
                        supabase.from(TABLE).select { filter { eq("doctor_id", uid) } }.data,
                    ) as JsonArray
                    val fresh = rows.firstOrNull()
                        ?.let { RecordJson.decodeFromJsonElement(PrescriptionSetup.serializer(), it) } ?: PrescriptionSetup()
                    store(uid, fresh, pending = false)
                    fresh
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never opened on this phone and no connection: don't start an
                // empty one, it would later overwrite the real one.
                local ?: throw e
            }
        }
    }

    override suspend fun save(change: (PrescriptionSetup) -> PrescriptionSetup): Result<PrescriptionSetup> = call {
        mutex.withLock {
            val uid = userId()
            val updated = change(local(uid) ?: error("Setup not loaded"))
            store(uid, updated, pending = true)
            try {
                push(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline: the next sync uploads it.
            }
            updated
        }
    }

    override suspend fun pushPending() = mutex.withLock {
        val uid = userId()
        if (pending(uid)) push(uid)
    }

    override suspend fun hasPending(): Boolean = supabase.auth.currentUserOrNull()?.let { pending(it.id) } == true

    private suspend fun local(uid: String): PrescriptionSetup? = dao.meta("$KEY:$uid")?.let {
        runCatching { RecordJson.decodeFromString(PrescriptionSetup.serializer(), it) }.getOrNull()
    }

    private suspend fun pending(uid: String): Boolean = dao.meta("$KEY-pending:$uid") == "1"

    private suspend fun store(uid: String, setup: PrescriptionSetup, pending: Boolean) {
        dao.setMeta(SyncMetaEntity("$KEY:$uid", RecordJson.encodeToString(PrescriptionSetup.serializer(), setup)))
        dao.setMeta(SyncMetaEntity("$KEY-pending:$uid", if (pending) "1" else "0"))
    }

    private suspend fun push(uid: String) {
        val setup = local(uid) ?: return
        val row = RecordJson.encodeToJsonElement(PrescriptionSetup.serializer(), setup).jsonObject
        supabase.from(TABLE).upsert(JsonObject(row + ("doctor_id" to JsonPrimitive(uid))))
        dao.setMeta(SyncMetaEntity("$KEY-pending:$uid", "0"))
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
        const val TABLE = "prescription_setup"
        const val KEY = "prescription_setup"
    }
}
