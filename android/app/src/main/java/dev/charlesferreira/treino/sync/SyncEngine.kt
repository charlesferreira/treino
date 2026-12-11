package dev.charlesferreira.treino.sync

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.charlesferreira.treino.data.SyncSchema
import dev.charlesferreira.treino.data.TreinoDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** What one sync did. */
data class SyncResult(val pushed: Int, val stale: Int, val pulled: Int)

/**
 * Push, then pull (server/README.md, "Sincronização").
 *
 * Push: pending_change, parents first, in batches of [batchSize]. Each row goes as it is now in
 * Room with updated_at = changed_at; a row that no longer exists goes as a tombstone. A batch the
 * server answered is taken out of pending_change by seq, so a change made meanwhile stays.
 *
 * Pull: every page from the cursor until more = false, then applied in one transaction with
 * sync_state.applying = 1 (the triggers stay quiet): upserts parents first, deletes children first.
 * A row changed here after the server's version is left alone (it goes up in the next push); a
 * pending change the server's version supersedes is dropped.
 *
 * The first sync of an account (cursor 0) pulls before it pushes, so what the server already has
 * wins over the rows [seedAll] queued with changed_at 0.
 */
class SyncEngine(
    private val db: TreinoDatabase,
    private val api: TreinoApi,
    private val batchSize: Int = 500,
) {
    private val lock = Mutex()
    private val sql: SupportSQLiteDatabase get() = db.openHelper.writableDatabase

    suspend fun sync(token: String): SyncResult = lock.withLock {
        var pulled = 0
        if (cursor() == 0L) pulled += pull(token)
        val (pushed, stale) = try {
            push(token)
        } catch (e: ApiException) {
            // A child whose parent the server never got (a row from before sync existed): send everything.
            if (e.code != "missing_parent") throw e
            seedAll()
            push(token)
        }
        pulled += pull(token)
        SyncResult(pushed, stale, pulled)
    }

    /** Queues every row (changed_at 0, so any version on the server wins). For a new account. */
    suspend fun seedAll() = db.withTransaction {
        for (table in SyncSchema.tables) {
            sql.execSQL(
                "INSERT OR IGNORE INTO pending_change (table_name, row_id, changed_at) SELECT '$table', id, 0 FROM `$table`",
            )
        }
    }

    /** A new sign-in: pull everything again (pending changes stay). */
    suspend fun startOver() = db.withTransaction {
        sql.execSQL("UPDATE sync_state SET cursor = 0, applying = 0 WHERE id = 1")
    }

    /** After signing out or in as someone else: the next sync starts from the beginning. */
    suspend fun reset() = db.withTransaction {
        sql.execSQL("UPDATE sync_state SET cursor = 0, applying = 0 WHERE id = 1")
        sql.execSQL("DELETE FROM pending_change")
    }

    suspend fun pendingCount(): Int = db.withTransaction {
        sql.query("SELECT COUNT(*) FROM pending_change").use { it.moveToFirst(); it.getInt(0) }
    }

    private suspend fun cursor(): Long = db.withTransaction {
        sql.query("SELECT cursor FROM sync_state WHERE id = 1").use { if (it.moveToFirst()) it.getLong(0) else 0L }
    }

    private class Pending(val seq: Long, val table: String, val rowId: String, val changedAt: Long)

    private suspend fun push(token: String): Pair<Int, Int> {
        var accepted = 0
        var stale = 0
        while (true) {
            val (seqs, changes) = db.withTransaction { nextBatch() }
            if (seqs.isEmpty()) break
            // since far ahead: this call only pushes; the pull below reads from the cursor.
            val page = api.sync(token, PUSH_ONLY, changes)
            accepted += page.accepted
            stale += page.stale
            db.withTransaction {
                seqs.chunked(500).forEach { chunk ->
                    sql.execSQL("DELETE FROM pending_change WHERE seq IN (${chunk.joinToString()})")
                }
            }
        }
        return accepted to stale
    }

    private fun nextBatch(): Pair<List<Long>, JsonObject> {
        val pending = sql.query(
            "SELECT seq, table_name, row_id, changed_at FROM pending_change ORDER BY ${SyncTables.parentOrder}, seq LIMIT $batchSize",
        ).use { c ->
            buildList { while (c.moveToNext()) add(Pending(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))) }
        }
        val byTable = linkedMapOf<String, MutableList<JsonElement>>()
        for (p in pending) {
            val table = SyncTables.all.firstOrNull { it.local == p.table } ?: continue
            val fields = sql.query(table.select, arrayOf(p.rowId)).use { c -> if (c.moveToFirst()) table.toJson(c) else null }
            val row = if (fields != null) {
                JsonObject(fields + mapOf("updated_at" to JsonPrimitive(p.changedAt), "deleted" to JsonPrimitive(false)))
            } else {
                JsonObject(mapOf("id" to JsonPrimitive(p.rowId), "updated_at" to JsonPrimitive(p.changedAt), "deleted" to JsonPrimitive(true)))
            }
            byTable.getOrPut(table.remote) { mutableListOf() }.add(row)
        }
        return pending.map { it.seq } to JsonObject(byTable.mapValues { JsonArray(it.value) })
    }

    private suspend fun pull(token: String): Int {
        var cursor = cursor()
        val rows = linkedMapOf<String, MutableList<Map<String, JsonElement>>>()
        var count = 0
        while (true) {
            val page = api.sync(token, cursor, JsonObject(emptyMap()))
            page.changes.forEach { (table, list) -> rows.getOrPut(table) { mutableListOf() }.addAll(list); count += list.size }
            cursor = page.cursor
            if (!page.more) break
        }
        db.withTransaction { apply(rows, cursor) }
        return count
    }

    private fun apply(rows: Map<String, List<Map<String, JsonElement>>>, cursor: Long) {
        sql.execSQL("UPDATE sync_state SET applying = 1 WHERE id = 1")
        val deletes = mutableListOf<Pair<SyncTable, String>>()
        for (table in SyncTables.all) {
            for (row in rows[table.remote].orEmpty()) {
                val id = row["id"]?.jsonPrimitive?.content ?: continue
                val updatedAt = row["updated_at"]?.jsonPrimitive?.long ?: 0L
                if (!serverWins(table.local, id, updatedAt)) continue
                if (row["deleted"]?.jsonPrimitive?.boolean == true) {
                    deletes += table to id
                } else {
                    val values = table.toValues(row)
                    if (sql.update(table.local, SQLiteDatabase.CONFLICT_ABORT, values, "id = ?", arrayOf(id)) == 0) {
                        sql.insert(table.local, SQLiteDatabase.CONFLICT_ABORT, values)
                    }
                }
            }
        }
        // Children first. A delete the foreign keys refuse (history still pointing at it) is skipped.
        for ((table, id) in deletes.sortedByDescending { (t, _) -> SyncTables.all.indexOf(t) }) {
            try {
                sql.delete(table.local, "id = ?", arrayOf(id))
            } catch (e: SQLiteConstraintException) {
                Log.w(TAG, "kept ${table.local} $id: ${e.message}")
            }
        }
        sql.execSQL("UPDATE sync_state SET cursor = ?, applying = 0 WHERE id = 1", arrayOf<Any>(cursor))
    }

    /**
     * True when the server's version should be applied: nothing pending here for the row, or the
     * pending change is not later (then it is dropped, the server already has something newer).
     */
    private fun serverWins(table: String, id: String, updatedAt: Long): Boolean {
        val changedAt = sql.query("SELECT changed_at FROM pending_change WHERE table_name = ? AND row_id = ?", arrayOf(table, id))
            .use { if (it.moveToFirst()) it.getLong(0) else null } ?: return true
        if (changedAt > updatedAt) return false
        sql.execSQL("DELETE FROM pending_change WHERE table_name = ? AND row_id = ?", arrayOf(table, id))
        return true
    }

    private companion object {
        const val TAG = "TreinoSync"
        /** Number.MAX_SAFE_INTEGER: no rev is above it, so the server sends nothing back. */
        const val PUSH_ONLY = 9_007_199_254_740_991L
    }
}
