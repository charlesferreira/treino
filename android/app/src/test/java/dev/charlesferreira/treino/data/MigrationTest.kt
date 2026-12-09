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

/**
 * A phone on version 1 keeps its exercises and gets every time exercise in minutes. The version 1
 * database is built from the exported schema (`schemas/.../1.json`); opening it with Room runs
 * [TreinoDatabase.MIGRATION_1_2] and validates the result against the version 2 entities.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    private fun createVersion1() {
        val schema = File("schemas/dev.charlesferreira.treino.data.TreinoDatabase/1.json").readText()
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
            sql.execSQL(
                "INSERT INTO exercise (id, legacy_id, name, group_name, kind, equipment, counts_two_dumbbells, step_kg, plate_kg, aliases, notes) " +
                    "VALUES ('plank', NULL, 'Prancha isométrica', 'core', 'time', 'other', 0, NULL, NULL, '[]', NULL)",
            )
            sql.version = 1
        }
    }

    @Test
    fun `1 to 2 keeps the exercises and adds the time unit in minutes`() = runTest {
        createVersion1()
        val db = Room.databaseBuilder(context, TreinoDatabase::class.java, name)
            .addMigrations(TreinoDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        val plank = db.exerciseDao().get("plank")!!.toDomain()
        assertEquals("Prancha isométrica", plank.name)
        assertEquals(TimeUnit.MINUTES, plank.timeUnit)

        db.exerciseDao().upsert(plank.copy(timeUnit = TimeUnit.SECONDS).toEntity())
        assertEquals(TimeUnit.SECONDS, db.exerciseDao().get("plank")!!.toDomain().timeUnit)
        db.close()
    }
}
