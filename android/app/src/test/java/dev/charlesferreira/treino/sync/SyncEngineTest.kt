package dev.charlesferreira.treino.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import dev.charlesferreira.treino.data.SettingsStore
import dev.charlesferreira.treino.data.TimerSwitches
import dev.charlesferreira.treino.data.TreinoDatabase
import dev.charlesferreira.treino.data.TreinoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Push and pull against [FakeServer], which follows server/src/training/sync.ts: rows keyed by id,
 * a rev that only grows, the later updated_at wins, tombstones with only the id, pages.
 */
@RunWith(RobolectricTestRunner::class)
class SyncEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = FakeServer()
    private val phones = mutableListOf<Phone>()

    private inner class Phone(name: String, batchSize: Int = 500) {
        val db = TreinoDatabase.inMemory(context)
        private val store = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "$name.preferences_pb") }
        private var clock = 1_000_000L
        val repo = TreinoRepository(db, SettingsStore(store, NoTimer), today = { "2026-12-11" }, now = { clock++ })
        val engine = SyncEngine(db, server, batchSize)

        fun pending(): List<Pair<String, String>> = query("SELECT table_name, row_id FROM pending_change ORDER BY seq") {
            it.getString(0) to it.getString(1)
        }

        fun count(table: String): Int = query("SELECT COUNT(*) FROM `$table`") { it.getInt(0) }.single()

        fun <T> query(sql: String, read: (android.database.Cursor) -> T): List<T> =
            db.openHelper.readableDatabase.query(sql).use { c -> buildList { while (c.moveToNext()) add(read(c)) } }

        init { phones += this }
    }

    private object NoTimer : TimerSwitches {
        override fun setSound(enabled: Boolean) = Unit
        override fun setVibration(enabled: Boolean) = Unit
    }

    @After
    fun tearDown() {
        phones.forEach { it.db.close() }
        scope.cancel()
    }

    @Test
    fun `every write is recorded once per row, deletes too, whatever DAO or cascade made it`() = runBlocking<Unit> {
        val phone = Phone("a")
        val ex = phone.repo.createExercise("Supino")
        phone.repo.logSet("2026-12-11", ex.id, 40.0, 10)
        phone.repo.logSet("2026-12-11", ex.id, 42.0, 8)
        val tables = phone.pending().map { it.first }
        assertEquals(1, tables.count { it == "exercise" })
        assertEquals(1, tables.count { it == "session" })
        assertEquals(2, tables.count { it == "set_entry" })

        phone.repo.deleteDay("2026-12-11")
        assertEquals(0, phone.count("set_entry"))
        // Still one pending row each, now pointing at nothing: they go up as tombstones.
        assertEquals(2, phone.pending().count { it.first == "set_entry" })
        assertEquals(1, phone.pending().count { it.first == "session" })

        // Rows applied from the server are not recorded.
        phone.db.openHelper.writableDatabase.execSQL("UPDATE sync_state SET applying = 1")
        phone.db.openHelper.writableDatabase.execSQL("UPDATE exercise SET name = 'X'")
        phone.db.openHelper.writableDatabase.execSQL("UPDATE sync_state SET applying = 0")
        assertEquals(1, phone.pending().count { it.first == "exercise" })
    }

    @Test
    fun `push goes parents first in batches, deleted rows go as tombstones, and the queue empties`() = runBlocking<Unit> {
        val phone = Phone("a", batchSize = 2)
        val ex = phone.repo.createExercise("Supino")
        val first = phone.repo.logSet("2026-12-11", ex.id, 40.0, 10)
        val second = phone.repo.logSet("2026-12-11", ex.id, 42.0, 8)
        phone.repo.deleteSet(second.id)

        val result = phone.engine.sync("token")

        assertEquals(4, result.pushed)
        assertEquals(listOf(listOf("exercise", "workout_session"), listOf("set_entry", "set_entry")), server.pushedTables)
        // Created and deleted before any push: the server never gets it.
        assertNull(server.row("set_entry", second.id))
        assertEquals("Supino", server.row("exercise", ex.id)!!.fields["name"]!!.jsonPrimitive.content)
        assertEquals(emptyList(), phone.pending())

        // Deleted after the server had it: a tombstone with only the id.
        phone.repo.deleteSet(first.id)
        phone.engine.sync("token")
        assertTrue(server.row("set_entry", first.id)!!.deleted)
        assertEquals(40.0, server.row("set_entry", first.id)!!.fields["weight_kg"]!!.jsonPrimitive.content.toDouble())
    }

    @Test
    fun `pull pages until the end, applies parents first and does not queue what it applied`() = runBlocking<Unit> {
        server.pageSize = 2
        server.put("exercise", exerciseRow("ex-1", "Remada", updatedAt = 10))
        server.put("workout", obj("id" to "w-1", "legacy_id" to null, "name" to "Costas", "position" to 0, "updated_at" to 10))
        server.put(
            "workout_item",
            obj(
                "id" to "i-1", "workout_id" to "w-1", "exercise_id" to "ex-1", "position" to 0, "sets" to 3,
                "reps_min" to 8, "reps_max" to 12, "minutes_min" to null, "minutes_max" to null, "rest_sec" to 90,
                "notes" to null, "updated_at" to 10,
            ),
        )
        server.put("workout_session", obj("id" to "s-1", "date" to "2026-12-10", "workout_id" to "w-1", "note" to "boa", "started_at" to 5, "ended_at" to null, "updated_at" to 10))
        server.put("set_entry", obj("id" to "set-1", "session_id" to "s-1", "exercise_id" to "ex-1", "position" to 0, "weight_kg" to 30.5, "reps" to 10, "logged_at" to 6, "updated_at" to 10))

        val phone = Phone("b")
        phone.engine.sync("token")

        val workout = phone.repo.observeWorkouts().first().single()
        assertEquals("Costas", workout.name)
        assertEquals(1, phone.count("set_entry"))
        assertEquals("Remada", phone.db.exerciseDao().get("ex-1")!!.name)
        assertEquals(emptyList(), phone.pending())
        assertEquals(server.rev, phone.query("SELECT cursor FROM sync_state") { it.getLong(0) }.single())

        // Later the server renames the workout and deletes the set (the Claude connector, say).
        server.put("workout", obj("id" to "w-1", "legacy_id" to null, "name" to "Costas e bíceps", "position" to 0, "updated_at" to 20))
        server.put("set_entry", server.row("set_entry", "set-1")!!.fields + mapOf("deleted" to JsonPrimitive(true), "updated_at" to JsonPrimitive(20)))
        phone.engine.sync("token")
        assertEquals("Costas e bíceps", phone.repo.observeWorkouts().first().single().name)
        assertEquals(0, phone.count("set_entry"))
        assertEquals(emptyList(), phone.pending())
    }

    @Test
    fun `a change made here after the server's version is kept and goes up next`() = runBlocking<Unit> {
        val phone = Phone("a")
        val ex = phone.repo.createExercise("Supino")
        phone.engine.sync("token")
        // The server has an older rename; the phone renamed it later and has not pushed yet.
        server.put("exercise", server.row("exercise", ex.id)!!.fields + mapOf("name" to JsonPrimitive("Velho"), "updated_at" to JsonPrimitive(1)))
        phone.repo.updateExercise(ex.copy(name = "Supino reto"))
        phone.engine.sync("token")
        assertEquals("Supino reto", phone.db.exerciseDao().get(ex.id)!!.name)
        assertEquals("Supino reto", server.row("exercise", ex.id)!!.fields["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `two phones on one account end with the same rows and no duplicates`() = runBlocking<Unit> {
        val a = Phone("a")
        val supino = a.repo.createExercise("Supino")
        a.repo.logSet("2026-12-11", supino.id, 40.0, 10)
        a.engine.seedAll()
        a.engine.sync("token")

        val b = Phone("b")
        // The same exercise id on the second phone, edited before it ever synced.
        b.db.exerciseDao().upsert(a.db.exerciseDao().get(supino.id)!!.copy(name = "Supino do B"))
        b.engine.seedAll()
        b.engine.sync("token")

        assertEquals(1, b.count("exercise"))
        assertEquals("Supino do B", b.db.exerciseDao().get(supino.id)!!.name)
        assertEquals(1, b.count("set_entry"))

        a.engine.sync("token")
        assertEquals("Supino do B", a.db.exerciseDao().get(supino.id)!!.name)
        assertEquals(1, a.count("exercise"))
    }

    @Test
    fun `seeded rows lose to what the server already has`() = runBlocking<Unit> {
        val a = Phone("a")
        val ex = a.repo.createExercise("Supino")
        a.engine.sync("token")
        server.put("exercise", server.row("exercise", ex.id)!!.fields + mapOf("name" to JsonPrimitive("Supino inclinado"), "updated_at" to JsonPrimitive(50)))

        val b = Phone("b")
        b.db.exerciseDao().upsert(a.db.exerciseDao().get(ex.id)!!)
        b.engine.reset()
        b.engine.seedAll()
        b.engine.sync("token")
        assertEquals("Supino inclinado", b.db.exerciseDao().get(ex.id)!!.name)
        assertEquals("Supino inclinado", server.row("exercise", ex.id)!!.fields["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a push the server refuses for a missing parent sends everything again`() = runBlocking<Unit> {
        val phone = Phone("a")
        val ex = phone.repo.createExercise("Supino")
        phone.repo.logSet("2026-12-11", ex.id, 40.0, 10)
        // As if the exercise and the day had been written before sync existed.
        phone.db.openHelper.writableDatabase.execSQL("DELETE FROM pending_change WHERE table_name != 'set_entry'")
        phone.engine.startOver()
        server.put("exercise", exerciseRow("other", "Outro", updatedAt = 1)) // cursor 0 pulls first, then pushes

        phone.engine.sync("token")
        assertEquals(1, server.rows("set_entry").size)
        assertEquals(emptyList(), phone.pending())
        assertNull(server.refused)
    }

    private fun exerciseRow(id: String, name: String, updatedAt: Long) = obj(
        "id" to id, "legacy_id" to null, "name" to name, "group_name" to "costas", "kind" to "load", "time_unit" to "min",
        "equipment" to "barbell", "counts_two_dumbbells" to false, "step_kg" to null, "plate_kg" to null,
        "aliases" to JsonArray(listOf(JsonPrimitive("remada curvada"))), "notes" to null, "updated_at" to updatedAt,
    )
}

internal fun obj(vararg pairs: Pair<String, Any?>): Map<String, JsonElement> = pairs.associate { (k, v) ->
    k to when (v) {
        null -> kotlinx.serialization.json.JsonNull
        is JsonElement -> v
        is String -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        else -> error("unexpected $v")
    }
}

/** The server's sync in memory: server/src/training/sync.ts, one person. */
internal class FakeServer : TreinoApi {
    class Row(val fields: Map<String, JsonElement>, val rev: Long) {
        val deleted get() = fields["deleted"]?.jsonPrimitive?.boolean == true
        val updatedAt get() = fields.getValue("updated_at").jsonPrimitive.long
    }

    private val order = listOf("exercise", "workout", "workout_item", "workout_session", "set_entry", "time_entry")
    private val parents = mapOf(
        "workout_item" to listOf("workout_id" to "workout", "exercise_id" to "exercise"),
        "workout_session" to listOf("workout_id" to "workout"),
        "set_entry" to listOf("session_id" to "workout_session", "exercise_id" to "exercise"),
        "time_entry" to listOf("session_id" to "workout_session", "exercise_id" to "exercise"),
    )
    private val tables = order.associateWith { linkedMapOf<String, Row>() }
    var rev = 0L
    var pageSize = 2000
    val pushedTables = mutableListOf<List<String>>()
    var refused: String? = null

    fun row(table: String, id: String) = tables.getValue(table)[id]
    fun rows(table: String) = tables.getValue(table).values.toList()

    fun put(table: String, fields: Map<String, JsonElement>) {
        val all = if ("deleted" in fields) fields else fields + ("deleted" to JsonPrimitive(false))
        tables.getValue(table)[all.getValue("id").jsonPrimitive.content] = Row(all, ++rev)
    }

    override suspend fun sync(token: String, since: Long, changes: JsonObject): SyncPage {
        val incoming = order.flatMap { t -> (changes[t] as? JsonArray).orEmpty().map { t to it.jsonObject } }
        // Foreign keys, checked at the end like the deferred ones on the server.
        for ((t, row) in incoming) {
            if (row["deleted"]?.jsonPrimitive?.boolean == true && row.size == 3) continue
            for ((column, parent) in parents[t].orEmpty()) {
                val id = (row[column] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                if (tables.getValue(parent)[id] == null && incoming.none { (pt, pr) -> pt == parent && pr["id"]!!.jsonPrimitive.content == id }) {
                    refused = "$t.$column"
                    throw ApiException(409, "missing_parent")
                }
            }
        }
        refused = null
        if (incoming.isNotEmpty()) pushedTables += incoming.map { it.first }
        var accepted = 0
        var stale = 0
        for ((t, row) in incoming) {
            val id = row.getValue("id").jsonPrimitive.content
            val updatedAt = row.getValue("updated_at").jsonPrimitive.long
            val current = tables.getValue(t)[id]
            val tombstoneOnly = row.size == 3 && row["deleted"]?.jsonPrimitive?.boolean == true
            when {
                current != null && current.updatedAt > updatedAt -> stale++
                tombstoneOnly && current == null -> accepted++
                tombstoneOnly -> { put(t, current!!.fields + mapOf("deleted" to JsonPrimitive(true), "updated_at" to JsonPrimitive(updatedAt))); accepted++ }
                else -> { put(t, row); accepted++ }
            }
        }
        val found = order.flatMap { t -> tables.getValue(t).values.filter { it.rev > since }.map { t to it } }.sortedBy { it.second.rev }
        val page = found.take(pageSize)
        return SyncPage(
            accepted, stale,
            cursor = page.lastOrNull()?.second?.rev ?: since,
            more = found.size > pageSize,
            changes = page.groupBy({ it.first }, { it.second.fields }),
        )
    }

    override suspend fun signInWithGoogle(idToken: String) = error("not used")
    override suspend fun startEmail(email: String) = error("not used")
    override suspend fun verifyEmail(email: String, code: String) = error("not used")
    override suspend fun me(token: String) = error("not used")
    override suspend fun signOut(token: String) = Unit
    override suspend fun deleteAccount(token: String) = Unit
}
