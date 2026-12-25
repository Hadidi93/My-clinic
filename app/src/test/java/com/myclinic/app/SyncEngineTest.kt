package com.myclinic.app

import com.myclinic.app.data.auth.SupabaseAuthRepository
import com.myclinic.app.data.files.ClinicalFileStore
import com.myclinic.app.data.files.StagedFileVault
import com.myclinic.app.data.local.CachedRowEntity
import com.myclinic.app.data.local.LocalDao
import com.myclinic.app.data.local.PendingOpEntity
import com.myclinic.app.data.local.SyncMetaEntity
import com.myclinic.app.data.sync.SyncEngine
import com.myclinic.app.data.sync.SyncOutcome
import com.myclinic.app.ui.components.OpenScreens
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.record.notingChanges
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.MemoryCodeVerifierCache
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

private fun json(vararg v: Pair<String, String?>) = JsonObject(v.associate { it.first to (it.second?.let(::JsonPrimitive) ?: JsonNull) })
private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull

/** The offline copy, in memory. */
private class MemoryDao : LocalDao() {
    val rows = linkedMapOf<Pair<String, String>, CachedRowEntity>()
    val ops = mutableListOf<PendingOpEntity>()
    val meta = mutableMapOf<String, String>()
    private var lastOp = 0L
    override fun observeAllRows(): Flow<List<CachedRowEntity>> = flowOf(rows.values.toList())
    override fun observePatientRows(patientId: String) = flowOf(rows.values.filter { it.patientId == patientId })
    override suspend fun getRow(table: String, id: String) = rows[table to id]
    override suspend fun upsertRows(rows: List<CachedRowEntity>) = rows.forEach { this.rows[it.tableName to it.id] = it }
    override suspend fun markOnServer(table: String, id: String) { rows[table to id]?.let { rows[table to id] = it.copy(onServer = true) } }
    override suspend fun syncedPatientIds() = rows.values.filter { it.onServer }.map { it.patientId }.distinct()
    override suspend fun deletePatientRows(patientId: String) { rows.values.removeAll { it.patientId == patientId } }
    override suspend fun insertOp(op: PendingOpEntity): Long { ops += op.copy(opId = ++lastOp); return lastOp }
    override suspend fun nextOps(limit: Int) = ops.filter { !it.failed }.take(limit)
    override suspend fun deleteOp(opId: Long) { ops.removeAll { it.opId == opId } }
    override suspend fun markOpFailed(opId: Long, error: String) = ops.replaceAll { if (it.opId == opId) it.copy(failed = true, lastError = error) else it }
    override suspend fun pendingOpsFor(table: String, id: String) = ops.count { it.tableName == table && it.rowId == id }
    override suspend fun pendingOpsForPatient(patientId: String) = ops.count { it.patientId == patientId }
    override fun observePendingCount() = flowOf(ops.count { !it.failed })
    override fun observeFailedCount() = flowOf(ops.count { it.failed })
    override suspend fun countAllOps() = ops.size
    override suspend fun deleteFailedOps() { ops.removeAll { it.failed } }
    override suspend fun retryFailedOps() = ops.replaceAll { it.copy(failed = false) }
    override suspend fun failedPatientIds() = ops.filter { it.failed }.map { it.patientId }.distinct()
    override suspend fun deleteUnsavedRows() { rows.values.removeAll { r -> !r.onServer && ops.none { it.tableName == r.tableName && it.rowId == r.id } } }
    override suspend fun meta(key: String) = meta[key]
    override suspend fun setMeta(meta: SyncMetaEntity) { this.meta[meta.key] = meta.value }
    override suspend fun clearCursors() { meta.keys.removeAll { it.startsWith("cursor:") } }
    override suspend fun clearRows() = rows.clear()
    override suspend fun clearOps() = ops.clear()
    override suspend fun clearMeta() = meta.clear()
}

private object NoFiles : StagedFileVault {
    override suspend fun put(path: String, bytes: ByteArray) = Unit
    override suspend fun get(path: String): ByteArray? = null
    override fun contains(path: String) = false
    override suspend fun remove(path: String) = Unit
    override fun clear() = Unit
}

/** A small stand-in for the server: tables, my_patient_ids and sync_pull. */
private class FakeServer {
    val tables = mutableMapOf<String, MutableMap<String, JsonObject>>()
    val mine = mutableSetOf<String>()
    val pulled = mutableListOf<JsonObject>()
    var status: HttpStatusCode? = null
    var offline = false
    var oldDatabase = false
    private var clock = 0

    private fun now() = "2026-01-01T%02d:%02d:00+00:00".format(clock / 60, clock % 60).also { clock += 10 }
    fun put(table: String, row: JsonObject) { tables.getOrPut(table) { linkedMapOf() }[row.text("id")!!] = JsonObject(row + ("updated_at" to JsonPrimitive(now()))) }
    private fun patientOf(table: String, row: JsonObject) = row.text(if (table == "patients") "id" else "patient_id")

    val engine = MockEngine { request ->
        if (offline) throw IOException("offline")
        val body = String(request.body.toByteArray())
        val name = request.url.encodedPath.substringAfterLast('/')
        fun answer(text: String, code: HttpStatusCode = HttpStatusCode.OK) = respond(text, code, headersOf("Content-Type", "application/json"))
        status?.let { return@MockEngine answer("""{"code":"X","message":"Demo"}""", it) }
        when {
            name == "my_patient_ids" -> answer(JsonArray(mine.map(::JsonPrimitive)).toString())
            name == "sync_pull" -> {
                val q = Json.parseToJsonElement(body).jsonObject.also { pulled += it }
                val some = (q["p_patients"] as? JsonArray)?.map { it.jsonPrimitive.content }
                if (oldDatabase && some != null) return@MockEngine answer("""{"code":"PGRST202","message":"Could not find the function public.sync_pull"}""", HttpStatusCode.NotFound)
                val table = q.text("p_table")!!
                val since = q.text("p_since")?.take(16)
                answer(JsonArray(tables[table].orEmpty().values.filter { r ->
                    val p = patientOf(table, r)
                    p in mine && (some == null || p in some) && (since == null || r.text("updated_at")!!.take(16) >= since)
                }.sortedBy { it.text("updated_at") }).toString())
            }
            request.method == HttpMethod.Patch -> {
                val id = request.url.parameters["id"]!!.removePrefix("eq.")
                val old = tables[name]?.get(id)?.takeIf { patientOf(name, it) in mine } ?: return@MockEngine answer("[]")
                put(name, JsonObject(old + Json.parseToJsonElement(body).jsonObject))
                answer("[${tables[name]!![id]}]")
            }
            request.method == HttpMethod.Post -> {
                val sent = Json.parseToJsonElement(body)
                val row = (sent as? JsonArray)?.first()?.jsonObject ?: sent.jsonObject
                check("_changed" !in row)
                if (name == "patients") mine += row.text("id")!!
                if (patientOf(name, row) !in mine) return@MockEngine answer("""{"code":"42501","message":"row-level security"}""", HttpStatusCode.Forbidden)
                put(name, row)
                answer("", HttpStatusCode.Created)
            }
            else -> answer("[]")
        }
    }
}

/** What reaches the server and the phone. Made-up patients only. */
class SyncEngineTest {
    @get:Rule val mainRule = MainDispatcherRule()
    private val server = FakeServer()
    private val dao = MemoryDao()
    private val supabase: SupabaseClient = createSupabaseClient("https://demo.supabase.co", "demo") {
        httpEngine = server.engine
        install(Auth) {
            sessionManager = MemorySessionManager()
            codeVerifierCache = MemoryCodeVerifierCache()
            autoLoadFromStorage = false
            alwaysAutoRefresh = false
            enableLifecycleCallbacks = false
        }
        install(Postgrest)
        install(Storage)
    }
    private val engine = SyncEngine(supabase, dao, ClinicalFileStore(supabase, NoFiles), FakeSetups(PrescriptionSetup()))

    private fun signedIn(block: suspend () -> Unit) = runBlocking {
        supabase.auth.importSession(UserSession("demo-token", "demo-refresh", expiresIn = 3600, tokenType = "bearer", user = UserInfo(aud = "authenticated", id = "d1")), autoRefresh = false)
        block()
    }

    private fun local(table: String, id: String) = dao.rows[table to id]?.json?.let { Json.parseToJsonElement(it).jsonObject }

    private suspend fun edit(table: String, row: JsonObject) {
        val before = local(table, row.text("id")!!)
        val patient = row.text(if (table == "patients") "id" else "patient_id")!!
        dao.saveLocalChange(CachedRowEntity(table, row.text("id")!!, patient, row.toString(), null, dao.rows[table to row.text("id")!!]?.onServer == true),
            PendingOpEntity(tableName = table, rowId = row.text("id")!!, patientId = patient, json = row.notingChanges(before).toString(), createdAtMillis = 0))
    }

    private fun share(id: String) {
        server.put("patients", json("id" to id, "full_name" to "Demo $id"))
        server.put("allergies", json("id" to "a-$id", "patient_id" to id, "allergen" to "Demo", "reaction" to null))
    }

    @Test
    fun `an older patient shared later arrives with the whole record`() = signedIn {
        share("old")
        repeat(3) { share("own$it"); server.mine += "own$it" }
        assertEquals(SyncOutcome.SUCCESS, engine.syncNow())
        assertNull(local("patients", "old"))
        server.mine += "old" // accepted a referral; nothing in the record changed
        engine.syncNow()
        assertNotNull(local("patients", "old"))
        assertNotNull("including allergies written long before", local("allergies", "a-old"))
        server.mine -= "old"
        engine.syncNow()
        assertNull("access ended", local("allergies", "a-old"))
        server.mine += "old"
        engine.syncNow()
        assertNotNull("and shared again", local("allergies", "a-old"))
    }

    @Test
    fun `a phone from before this check downloads everything once, then only what is new`() = signedIn {
        share("old"); server.mine += "old"
        dao.setMeta(SyncMetaEntity("owner_user_id", "d1"))
        dao.setMeta(SyncMetaEntity("cursor:allergies", "2026-01-01T09:00:00Z"))
        engine.syncNow()
        assertNotNull(local("allergies", "a-old"))
        server.pulled.clear()
        engine.syncNow()
        assertTrue(server.pulled.none { "p_patients" in it })
        assertNotNull(server.pulled.first { it.text("p_table") == "allergies" }.text("p_since"))
    }

    @Test
    fun `with an older database everything else still syncs, and the rest follows later`() = signedIn {
        engine.syncNow()
        share("p"); server.mine += "p"
        repeat(2) { share("x$it") }
        dao.setMeta(SyncMetaEntity("cursor:allergies", "2026-01-01T09:00:00Z"))
        server.oldDatabase = true
        server.put("patients", json("id" to "p", "full_name" to "Demo changed"))
        assertEquals(SyncOutcome.SUCCESS, engine.syncNow())
        assertNotNull("a patient added on another device stays visible", local("patients", "p"))
        server.oldDatabase = false
        engine.syncNow()
        assertNotNull(local("allergies", "a-p"))
    }

    @Test
    fun `two doctors editing different fields of one entry keep both edits`() = signedIn {
        share("p"); server.mine += "p"
        engine.syncNow()
        edit("allergies", JsonObject(local("allergies", "a-p")!! + ("reaction" to JsonPrimitive("Demo rash"))))
        server.put("allergies", JsonObject(server.tables["allergies"]!!["a-p"]!! + ("allergen" to JsonPrimitive("Demo corrected"))))
        engine.syncNow()
        val row = server.tables["allergies"]!!["a-p"]!!
        assertEquals("Demo corrected" to "Demo rash", row.text("allergen") to row.text("reaction"))
        assertEquals("Demo corrected", local("allergies", "a-p")!!.text("allergen"))
    }

    @Test
    fun `a server problem keeps the change waiting instead of giving it up`() = signedIn {
        share("p"); server.mine += "p"
        engine.syncNow()
        edit("allergies", JsonObject(local("allergies", "a-p")!! + ("reaction" to JsonPrimitive("Demo rash"))))
        for (code in listOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.Unauthorized, HttpStatusCode.TooManyRequests)) {
            server.status = code
            engine.syncNow()
            assertFalse("$code", dao.ops.single().failed)
        }
        server.status = null
        engine.syncNow()
        assertTrue(dao.ops.isEmpty())
        assertEquals("Demo rash", server.tables["allergies"]!!["a-p"]!!.text("reaction"))
    }

    @Test
    fun `a refused change is reported, and discarding it brings back the server's version`() = signedIn {
        share("p"); server.mine += "p"
        engine.syncNow()
        edit("allergies", JsonObject(local("allergies", "a-p")!! + ("reaction" to JsonPrimitive("Demo rash"))))
        edit("allergies", json("id" to "new", "patient_id" to "p", "allergen" to "Demo new"))
        server.mine -= "p" // access ended meanwhile
        engine.syncNow()
        assertEquals("never lost silently", 2, dao.ops.count { it.failed })
        server.mine += "p"
        engine.discardFailed()
        assertNull("an entry that was never saved doesn't look saved", local("allergies", "new"))
        engine.syncNow()
        assertNull(local("allergies", "a-p")!!.text("reaction"))
    }

    @Test
    fun `a refused change can be sent again`() = signedIn {
        share("p"); server.mine += "p"
        engine.syncNow()
        edit("allergies", json("id" to "new", "patient_id" to "p", "allergen" to "Demo new"))
        server.mine -= "p"
        engine.syncNow()
        server.mine += "p"
        dao.retryFailedOps()
        engine.syncNow()
        assertNotNull(server.tables["allergies"]!!["new"])
    }

    @Test
    fun `a new patient is uploaded with their entries and not downloaded again`() = signedIn {
        engine.syncNow()
        edit("patients", json("id" to "n", "full_name" to "Demo New"))
        edit("allergies", json("id" to "an", "patient_id" to "n", "allergen" to "Demo"))
        edit("allergies", json("id" to "an", "patient_id" to "n", "allergen" to "Demo 2"))
        server.pulled.clear()
        assertEquals(SyncOutcome.SUCCESS, engine.syncNow())
        assertEquals("Demo 2", server.tables["allergies"]!!["an"]!!.text("allergen"))
        assertTrue(server.pulled.none { "p_patients" in it })
    }

    @Test
    fun `signing out works without a connection`() = signedIn {
        server.offline = true
        SupabaseAuthRepository(supabase).signOut()
        assertNull(supabase.auth.currentSessionOrNull())
    }

    @Test
    fun `screenshots stay blocked while one protected screen replaces another`() {
        val screens = OpenScreens<Any>()
        val window = Any()
        assertTrue(screens.opened(window))
        assertFalse(screens.opened(window)) // the next screen
        assertFalse("the first one leaves", screens.closed(window))
        assertTrue(screens.closed(window))
        assertTrue(screens.opened(window))
    }
}
