package com.myclinic.app.data.sync

import com.myclinic.app.data.files.ClinicalFileStore
import com.myclinic.app.data.local.CachedRowEntity
import com.myclinic.app.data.local.LocalDao
import com.myclinic.app.data.local.SyncMetaEntity
import com.myclinic.app.data.prescription.PrescriptionSetupRepository
import com.myclinic.domain.record.RecordJson
import com.myclinic.domain.record.RecordTable
import com.myclinic.domain.record.forUpload
import com.myclinic.domain.record.onlyChanges
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.io.IOException
import kotlin.time.Duration.Companion.seconds

data class SyncStatus(
    val running: Boolean = false,
    val offline: Boolean = false,
    val lastSyncedAt: Instant? = null,
)

enum class SyncOutcome { SUCCESS, NOT_SIGNED_IN, NETWORK_ERROR, ERROR }

/**
 * Keeps the encrypted offline copy in step with the server:
 *  1. PUSH  local changes (the outbox) in the order they were made.
 *  2. PULL  rows changed on the server since the last sync, page by page.
 *     Patients this doctor was just given (shared or transferred) are fetched
 *     whole: their older entries didn't change, so they wouldn't be noticed.
 *  3. PURGE patients this doctor can no longer edit (co-management ended,
 *           transferred away), so their data doesn't stay on the phone.
 *
 * Conflicts: if a row has an un-uploaded local change, the local version
 * wins until it is uploaded; otherwise the server version wins. Only the
 * edited columns are uploaded.
 */
class SyncEngine(
    private val supabase: SupabaseClient,
    private val dao: LocalDao,
    private val files: ClinicalFileStore,
    private val prescriptionSetup: PrescriptionSetupRepository,
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    suspend fun syncNow(): SyncOutcome = mutex.withLock {
        val userId = supabase.auth.currentUserOrNull()?.id ?: return SyncOutcome.NOT_SIGNED_IN
        _status.update { it.copy(running = true) }
        try {
            ensureCacheBelongsTo(userId)
            val created = push()
            pushPrescriptionSetup()
            val allowed = myPatientIds()
            val complete = completePatients()
            val given = if (complete == null) emptySet() else allowed - complete - created
            if (complete == null) dao.clearCursors() // unknown: download everything once
            val fetched = pullPatients(given)
            pull()
            purge(allowed)
            rememberComplete(if (fetched) allowed else allowed - given) // not fetched: tried again next time
            _status.update { it.copy(running = false, offline = false, lastSyncedAt = Clock.System.now()) }
            SyncOutcome.SUCCESS
        } catch (e: CancellationException) {
            _status.update { it.copy(running = false) }
            throw e
        } catch (e: Exception) {
            val network = e.isNetworkError()
            _status.update { it.copy(running = false, offline = network) }
            if (network) SyncOutcome.NETWORK_ERROR else SyncOutcome.ERROR
        }
    }

    /** If a different doctor signs in on this phone, the previous doctor's cache is wiped first. */
    private suspend fun ensureCacheBelongsTo(userId: String) {
        val owner = dao.meta(META_OWNER)
        if (owner != null && owner != userId) dao.clearEverything()
        if (owner != userId) dao.setMeta(SyncMetaEntity(META_OWNER, userId))
    }

    /** Returns the patients that were created by this. */
    private suspend fun push(): Set<String> {
        val created = mutableSetOf<String>()
        while (true) {
            val ops = dao.nextOps(50)
            if (ops.isEmpty()) return created
            for (op in ops) {
                val row = RecordJson.parseToJsonElement(op.json).jsonObject
                val onServer = dao.getRow(op.tableName, op.rowId)?.onServer == true
                try {
                    // A new attachment: upload its file first, so the row never points to a missing file.
                    if (op.tableName == RecordTable.ATTACHMENTS.tableName) {
                        row.text("storage_path")?.let { files.uploadStaged(it) }
                    }
                    if (onServer) update(op.tableName, op.rowId, row.onlyChanges()) else insertOrUpdate(op.tableName, op.rowId, row)
                    dao.deleteOp(op.opId)
                    dao.markOnServer(op.tableName, op.rowId)
                    if (op.tableName == RecordTable.PATIENTS.tableName && !onServer) created += op.rowId
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e.isNetworkError() || e.isTemporary()) throw e // it stays in line
                    // The server refused this change (e.g. access was removed).
                    // Keep it aside and tell the user rather than retrying forever.
                    dao.markOpFailed(op.opId, e.message.orEmpty().take(300))
                }
            }
        }
    }

    /** Templates and medicines changed offline. If the server refuses them, the patients' data must still sync. */
    private suspend fun pushPrescriptionSetup() {
        try {
            prescriptionSetup.pushPending()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isNetworkError()) throw e
        }
    }

    private suspend fun insertOrUpdate(table: String, id: String, row: JsonObject) {
        try {
            supabase.from(table).insert(row.forUpload())
        } catch (e: Exception) {
            // Already there (e.g. an earlier upload succeeded but the reply was lost).
            if (e.message.orEmpty().contains("23505") || e.message.orEmpty().contains("duplicate key")) {
                update(table, id, row.forUpload())
            } else {
                throw e
            }
        }
    }

    private suspend fun update(table: String, id: String, row: JsonObject) {
        val payload = JsonObject(row.filterKeys { it !in NOT_UPDATABLE })
        if (payload.isEmpty()) return
        val updated = supabase.from(table).update(payload) {
            select()
            filter { eq("id", id) }
        }
        // Without access the server changes nothing and reports no error.
        if ((RecordJson.parseToJsonElement(updated.data) as? JsonArray).isNullOrEmpty()) error("No access to this entry any more")
    }

    /** The whole record of these patients. False: the database is older than the app and can't do that yet. */
    private suspend fun pullPatients(ids: Set<String>): Boolean {
        for (some in ids.chunked(50)) {
            for (table in RecordTable.entries) {
                var since: String? = null
                var afterId = ZERO_UUID
                while (true) {
                    val rows = try {
                        pullPage(table, since, afterId, some)
                    } catch (e: RestException) {
                        if (e.message.orEmpty().contains("Could not find the function")) return false
                        throw e
                    }
                    val last = rows?.lastOrNull() ?: break
                    apply(table, rows)
                    since = last.text("updated_at")
                    afterId = last.text("id") ?: break
                    if (rows.size < PAGE_SIZE) break
                }
            }
        }
        return true
    }

    /** Null: the database doesn't know this table yet (the app is newer); everything else must still sync. */
    private suspend fun pullPage(table: RecordTable, since: String?, afterId: String, patients: List<String>? = null): List<JsonObject>? {
        val result = try {
            supabase.postgrest.rpc(
                "sync_pull",
                buildJsonObject {
                    put("p_table", table.tableName)
                    put("p_since", since)
                    put("p_after_id", afterId)
                    put("p_limit", PAGE_SIZE)
                    if (patients != null) put("p_patients", JsonArray(patients.map(::JsonPrimitive)))
                },
            )
        } catch (e: RestException) {
            if (e.message.orEmpty().contains("Unknown table")) return null
            throw e
        }
        return (RecordJson.parseToJsonElement(result.data) as? JsonArray).orEmpty().map { it.jsonObject }
    }

    private suspend fun pull() {
        for (table in RecordTable.entries) {
            val cursorKey = "cursor:${table.tableName}"
            // Re-read the last two minutes each time: rows committed slightly
            // out of order are then never missed (re-applying is harmless).
            var since: String? = dao.meta(cursorKey)?.let { Instant.parse(it).minus(120.seconds).toString() }
            var afterId = ZERO_UUID
            var newest: String? = null
            while (true) {
                val rows = pullPage(table, since, afterId) ?: break
                apply(table, rows)
                val last = rows.lastOrNull() ?: break
                since = last.text("updated_at")
                afterId = last.text("id") ?: break
                newest = since
                if (rows.size < PAGE_SIZE) break
            }
            newest?.let { value ->
                runCatching { Instant.parse(value) }.getOrNull()?.let {
                    dao.setMeta(SyncMetaEntity(cursorKey, it.toString()))
                }
            }
        }
    }

    private suspend fun apply(table: RecordTable, rows: List<JsonObject>) {
        val toStore = mutableListOf<CachedRowEntity>()
        for (row in rows) {
            val id = row.text("id") ?: continue
            val patientId = (if (table == RecordTable.PATIENTS) id else row.text("patient_id")) ?: continue
            if (dao.pendingOpsFor(table.tableName, id) > 0) {
                dao.markOnServer(table.tableName, id) // local edit wins until uploaded
                continue
            }
            toStore += CachedRowEntity(table.tableName, id, patientId, row.toString(), row.text("updated_at"), onServer = true)
        }
        if (toStore.isNotEmpty()) dao.upsertRows(toStore)
    }

    private suspend fun myPatientIds(): Set<String> =
        (RecordJson.parseToJsonElement(supabase.postgrest.rpc("my_patient_ids").data) as? JsonArray)
            .orEmpty().mapNotNullTo(mutableSetOf()) { (it as? JsonPrimitive)?.contentOrNull }

    /** The patients whose whole record is on this phone; null if never noted. */
    private suspend fun completePatients(): Set<String>? =
        dao.meta(META_COMPLETE)?.split(',')?.filterTo(mutableSetOf()) { it.isNotEmpty() }

    private suspend fun rememberComplete(ids: Set<String>) = dao.setMeta(SyncMetaEntity(META_COMPLETE, ids.joinToString(",")))

    /** Gives up the refused changes: the server's version of these patients is downloaded again. */
    suspend fun discardFailed() = mutex.withLock {
        val patients = dao.failedPatientIds().toSet()
        dao.deleteFailedOps()
        dao.deleteUnsavedRows()
        completePatients()?.let { rememberComplete(it - patients) }
        Unit
    }

    private suspend fun purge(allowed: Set<String>) {
        for (patientId in dao.syncedPatientIds()) {
            if (patientId !in allowed && dao.pendingOpsForPatient(patientId) == 0) {
                dao.deletePatientRows(patientId)
            }
        }
    }

    suspend fun clearLocalData() = mutex.withLock {
        dao.clearEverything()
        files.clearStaged()
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val META_OWNER = "owner_user_id"
        const val META_COMPLETE = "complete_patients"
        const val PAGE_SIZE = 500
        const val ZERO_UUID = "00000000-0000-0000-0000-000000000000"
        /** Columns never sent in an update (fixed at creation, or set by the server). */
        val NOT_UPDATABLE = setOf("id", "owner_id", "created_by", "created_at", "updated_at")
    }
}

/** The server is busy or restarting, or the login must be renewed: not a refusal. */
fun Throwable.isTemporary(): Boolean = this is RestException && (statusCode >= 500 || statusCode in setOf(401, 408, 429))

fun Throwable.isNetworkError(): Boolean =
    this is HttpRequestException || this is HttpRequestTimeoutException || this is IOException ||
        cause?.let { it !== this && it.isNetworkError() } == true
