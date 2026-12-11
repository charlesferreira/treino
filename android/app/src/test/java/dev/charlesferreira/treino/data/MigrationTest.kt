package dev.charlesferreira.treino.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import dev.charlesferreira.treino.domain.TimeUnit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A phone on version 1 keeps its exercises and gets every time exercise in minutes. The version 1
 * database is built from the exported schema (`schemas/.../1.json`); opening it with Room runs
 * [TreinoDatabase.MIGRATION_1_2] and validates the result against the version 2 entities.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    private fun createVersion1() = createVersion(1) { sql ->
        sql.execSQL(
            "INSERT INTO exercise (id, legacy_id, name, group_name, kind, equipment, counts_two_dumbbells, step_kg, plate_kg, aliases, notes) " +
                "VALUES ('plank', NULL, 'Prancha isométrica', 'core', 'time', 'other', 0, NULL, NULL, '[]', NULL)",
        )
    }

    /** A database file exactly as Room made it at [version] (from the exported schema), with [seed] in it. */
    private fun createVersion(version: Int, seed: (SQLiteDatabase) -> Unit) {
        val schema = File("schemas/dev.charlesferreira.treino.data.TreinoDatabase/$version.json").readText()
        val db = Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
            db.getValue("entities").jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e.getValue("tableName").jsonPrimitive.content
                sql.execSQL(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { index ->
                    sql.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            db.getValue("setupQueries").jsonArray.forEach { sql.execSQL(it.jsonPrimitive.content) }
            seed(sql)
            sql.version = version
        }
    }

    @Test
    fun `1 to 2 keeps the exercises and adds the time unit in minutes`() = runTest {
        createVersion1()
        val db = Room.databaseBuilder(context, TreinoDatabase::class.java, name)
            .addMigrations(TreinoDatabase.MIGRATION_1_2, TreinoDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        val plank = db.exerciseDao().get("plank")!!.toDomain()
        assertEquals("Prancha isométrica", plank.name)
        assertEquals(TimeUnit.MINUTES, plank.timeUnit)

        db.exerciseDao().upsert(plank.copy(timeUnit = TimeUnit.SECONDS).toEntity())
        assertEquals(TimeUnit.SECONDS, db.exerciseDao().get("plank")!!.toDomain().timeUnit)
        db.close()
    }

    @Test
    fun `2 to 3 adds the sync tables and triggers, and the rows already there are not queued`() = runTest {
        createVersion(2) { sql ->
            sql.execSQL(
                "INSERT INTO exercise (id, legacy_id, name, group_name, kind, time_unit, equipment, counts_two_dumbbells, step_kg, plate_kg, aliases, notes) " +
                    "VALUES ('supino', NULL, 'Supino', 'peito', 'load', 'min', 'barbell', 0, NULL, NULL, '[]', NULL)",
            )
            sql.execSQL("INSERT INTO session (id, date, workout_id, note, started_at, ended_at) VALUES ('s1', '2026-12-01', NULL, NULL, NULL, NULL)")
        }
        val db = Room.databaseBuilder(context, TreinoDatabase::class.java, name)
            .addMigrations(TreinoDatabase.MIGRATION_1_2, TreinoDatabase.MIGRATION_2_3)
            .addCallback(SyncSchema.callback)
            .allowMainThreadQueries()
            .build()
        val sql = db.openHelper.writableDatabase
        fun pending() = sql.query("SELECT table_name, row_id FROM pending_change ORDER BY seq").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
        assertEquals("Supino", db.exerciseDao().get("supino")!!.name)
        assertEquals(emptyList(), pending())
        sql.query("SELECT cursor, applying FROM sync_state WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0L, c.getLong(0))
            assertEquals(0, c.getInt(1))
        }

        db.exerciseDao().upsert(db.exerciseDao().get("supino")!!.copy(name = "Supino reto"))
        db.sessionDao().delete("s1")
        assertEquals(listOf("exercise" to "supino", "session" to "s1"), pending())
        db.close()
    }
}
