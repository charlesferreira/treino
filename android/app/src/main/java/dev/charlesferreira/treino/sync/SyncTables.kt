package dev.charlesferreira.treino.sync

import android.content.ContentValues
import android.database.Cursor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * The six synced tables as the server sees them: field names are the Room column names, so a row
 * goes up and comes down as it is. Only the session table has another name on the server
 * (workout_session). Order: parents first.
 */
internal enum class ColumnType { TEXT, INT, REAL, BOOL, JSON_LIST }

internal data class Column(val name: String, val type: ColumnType)

internal data class SyncTable(val local: String, val remote: String, val columns: List<Column>) {
    val select = "SELECT ${columns.joinToString { "`${it.name}`" }} FROM `$local` WHERE id = ?"

    /** The row at the cursor's position as server JSON (without updated_at and deleted). */
    fun toJson(cursor: Cursor): Map<String, JsonElement> = columns.mapIndexed { i, c ->
        c.name to if (cursor.isNull(i)) JsonNull else when (c.type) {
            ColumnType.TEXT -> JsonPrimitive(cursor.getString(i))
            ColumnType.INT -> JsonPrimitive(cursor.getLong(i))
            ColumnType.REAL -> JsonPrimitive(cursor.getDouble(i))
            ColumnType.BOOL -> JsonPrimitive(cursor.getLong(i) != 0L)
            ColumnType.JSON_LIST -> Json.parseToJsonElement(cursor.getString(i).ifBlank { "[]" })
        }
    }.toMap()

    /** A row from the server as Room values. A field the server left out goes in as null. */
    fun toValues(row: Map<String, JsonElement>): ContentValues = ContentValues().apply {
        for (c in columns) {
            val v = row[c.name]
            if (v == null || v is JsonNull) {
                if (c.type == ColumnType.JSON_LIST) put(c.name, "[]") else putNull(c.name)
                continue
            }
            when (c.type) {
                ColumnType.TEXT -> put(c.name, v.jsonPrimitive.content)
                ColumnType.INT -> put(c.name, v.jsonPrimitive.long)
                ColumnType.REAL -> put(c.name, v.jsonPrimitive.double)
                ColumnType.BOOL -> put(c.name, if (v.jsonPrimitive.boolean) 1 else 0)
                ColumnType.JSON_LIST -> put(c.name, (v as? JsonArray ?: JsonArray(emptyList())).toString())
            }
        }
    }
}

internal object SyncTables {
    private fun t(name: String) = Column(name, ColumnType.TEXT)
    private fun i(name: String) = Column(name, ColumnType.INT)
    private fun r(name: String) = Column(name, ColumnType.REAL)

    val all = listOf(
        SyncTable(
            "exercise", "exercise",
            listOf(
                t("id"), t("legacy_id"), t("name"), t("group_name"), t("kind"), t("time_unit"), t("equipment"),
                Column("counts_two_dumbbells", ColumnType.BOOL), r("step_kg"), r("plate_kg"),
                Column("aliases", ColumnType.JSON_LIST), t("notes"),
            ),
        ),
        SyncTable("workout", "workout", listOf(t("id"), t("legacy_id"), t("name"), i("position"))),
        SyncTable(
            "workout_item", "workout_item",
            listOf(
                t("id"), t("workout_id"), t("exercise_id"), i("position"), i("sets"), i("reps_min"), i("reps_max"),
                r("minutes_min"), r("minutes_max"), i("rest_sec"), t("notes"),
            ),
        ),
        SyncTable(
            "session", "workout_session",
            listOf(t("id"), t("date"), t("workout_id"), t("note"), i("started_at"), i("ended_at")),
        ),
        SyncTable(
            "set_entry", "set_entry",
            listOf(t("id"), t("session_id"), t("exercise_id"), i("position"), r("weight_kg"), i("reps"), i("logged_at")),
        ),
        SyncTable(
            "time_entry", "time_entry",
            listOf(
                t("id"), t("session_id"), t("exercise_id"), i("position"), r("minutes"), r("km"), t("place"),
                i("logged_at"),
            ),
        ),
    )

    fun byLocal(name: String): SyncTable = all.first { it.local == name }
    fun byRemote(name: String): SyncTable? = all.firstOrNull { it.remote == name }

    /** ORDER BY expression that puts parents first. */
    val parentOrder = "CASE table_name " +
        all.mapIndexed { i, table -> "WHEN '${table.local}' THEN $i" }.joinToString(" ") + " ELSE 99 END"
}
