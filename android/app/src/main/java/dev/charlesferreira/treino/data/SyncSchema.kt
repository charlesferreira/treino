package dev.charlesferreira.treino.data

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The sync bookkeeping that lives in SQL: the triggers that record every change to the six synced
 * tables in pending_change, and the single sync_state row. The DAOs know nothing of sync; every
 * write, whatever DAO or cascade made it, passes through these triggers.
 *
 * While a pull is applied, sync_state.applying is 1 and the triggers stay quiet, so rows that came
 * from the server are not pushed back.
 */
object SyncSchema {
    /** The synced tables, parents first. Names are the Room ones (the server calls session workout_session). */
    val tables = listOf("exercise", "workout", "workout_item", "session", "set_entry", "time_entry")

    /** Epoch milliseconds in SQLite. */
    private const val NOW_MS = "CAST(ROUND((julianday('now') - 2440587.5) * 86400000) AS INTEGER)"

    private const val QUIET = "(SELECT applying FROM sync_state WHERE id = 1) = 0"

    /** The same statements Room runs for [PendingChangeEntity] and [SyncStateEntity] (schemas/3.json). */
    fun createTables(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `pending_change` (`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`table_name` TEXT NOT NULL, `row_id` TEXT NOT NULL, `changed_at` INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_pending_change_table_name_row_id` ON `pending_change` (`table_name`, `row_id`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_state` (`id` INTEGER NOT NULL, `cursor` INTEGER NOT NULL, " +
                "`applying` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
        )
    }

    /** The sync_state row and the triggers. Safe to run more than once. */
    fun install(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT OR IGNORE INTO sync_state (id, cursor, applying) VALUES (1, 0, 0)")
        // DELETE then INSERT, not INSERT OR REPLACE: an outer INSERT OR ABORT would override the
        // trigger's conflict clause and fail on the second change of a row.
        for (table in tables) {
            for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `sync_${table}_${event.lowercase()}` AFTER $event ON `$table` " +
                        "WHEN $QUIET BEGIN " +
                        "DELETE FROM pending_change WHERE table_name = '$table' AND row_id = $row.id; " +
                        "INSERT INTO pending_change (table_name, row_id, changed_at) " +
                        "VALUES ('$table', $row.id, $NOW_MS); END",
                )
            }
        }
    }

    val callback = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = install(db)

        // A crash in the middle of a pull would leave applying at 1 and the triggers off for good.
        override fun onOpen(db: SupportSQLiteDatabase) {
            install(db)
            db.execSQL("UPDATE sync_state SET applying = 0 WHERE id = 1")
        }
    }
}
