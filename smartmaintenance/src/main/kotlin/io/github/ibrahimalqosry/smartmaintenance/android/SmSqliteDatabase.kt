// The App database tab in QosriStudio Care for an SQLite file: support sees the tables and rows, runs read-only
// queries, and (only when the user ticked "Change data in this app for me", after a backup in the same session)
// changes one row at a time. Each change comes back with the row before and after, and is in the team's audit log.
package io.github.ibrahimalqosry.smartmaintenance.android

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import io.github.ibrahimalqosry.smartmaintenance.SmDatabase
import io.github.ibrahimalqosry.smartmaintenance.smWhere
import org.json.JSONObject
import java.io.File

/**
 * Reads use a read-only connection of their own; a change uses its own connection in a transaction, checked against
 * the table's real columns. `SmSqliteBackup` returns one of these from `database()`.
 */
open class SmSqliteDatabase(private val file: () -> File) : SmDatabase {
    constructor(path: File) : this({ path })

    private fun <T> use(readOnly: Boolean, block: (SQLiteDatabase) -> T): T {
        val db = SQLiteDatabase.openDatabase(file().path, null, if (readOnly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE)
        return db.use {
            // While the app itself is writing, wait for it (up to 3 s) instead of failing at once
            it.rawQuery("PRAGMA busy_timeout = 3000", null).use { c -> c.moveToFirst() }
            block(it)
        }
    }

    private fun tables(db: SQLiteDatabase): List<String> =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name <> 'android_metadata' ORDER BY name", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private fun columns(db: SQLiteDatabase, table: String): List<Map<String, Any?>> =
        db.rawQuery("PRAGMA table_info(${q(table)})", null).use { c ->
            buildList {
                while (c.moveToNext()) add(mapOf("name" to c.getString(1), "type" to c.getString(2), "pk" to (c.getInt(5) > 0), "notNull" to (c.getInt(3) == 1)))
            }
        }

    private fun table(db: SQLiteDatabase, name: String): String {
        require(IDENT.matches(name) && name in tables(db)) { "NO_SUCH_TABLE" }
        return name
    }

    /** The App database tab's list: the table names only, one query, no rows read. */
    override fun tableList(): Map<String, Any?> = use(true) { db -> mapOf("tables" to tables(db).map { mapOf("name" to it) }) }

    override fun schema(): Map<String, Any?> = use(true) { db ->
        mapOf("tables" to tables(db).map { t ->
            val sql = db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(t)).use { if (it.moveToFirst()) it.getString(0) ?: "" else "" }
            mapOf("name" to t, "columns" to columns(db, t), "rows" to db.rawQuery("SELECT count(*) FROM ${q(t)}", null).use { it.moveToFirst(); it.getLong(0) },
                "rowid" to !sql.uppercase().contains("WITHOUT ROWID"))
        })
    }

    override val supportsFilters: Boolean get() = true

    override fun rows(table: String, offset: Int, limit: Int, search: String?, orderBy: String?, desc: Boolean): Map<String, Any?> =
        rows(table, offset, limit, search, orderBy, desc, null)

    override fun rows(table: String, offset: Int, limit: Int, search: String?, orderBy: String?, desc: Boolean, filters: Map<String, String>?): Map<String, Any?> = use(true) { db ->
        val t = table(db, table)
        val info = columns(db, t)
        val cols = info.map { it["name"] as String }
        val ddl = db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(t)).use { if (it.moveToFirst()) it.getString(0) ?: "" else "" }
        val (where, args) = smWhere(cols, search, filters)
        val order = if (orderBy != null && orderBy in cols) " ORDER BY ${q(orderBy)}${if (desc) " DESC" else ""}" else " ORDER BY rowid"
        val total = db.rawQuery("SELECT count(*) FROM ${q(t)}$where", args.toTypedArray()).use { it.moveToFirst(); it.getLong(0) }
        val from = offset.coerceAtLeast(0)
        val list = db.rawQuery("SELECT rowid AS __rowid, * FROM ${q(t)}$where$order LIMIT ${limit.coerceIn(1, 100)} OFFSET $from", args.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(listOf<Any?>(c.getLong(0)) + cols.indices.map { cell(c, it + 1) }) }
        }
        // The opened table's columns come with its rows (the list itself has names only)
        fit(linkedMapOf("table" to t, "columns" to cols, "rows" to list.toMutableList(), "total" to total, "offset" to from,
            "schema" to mapOf("columns" to info, "rowid" to !ddl.uppercase().contains("WITHOUT ROWID"))))
    }

    override fun select(sql: String, limit: Int): Map<String, Any?> = use(true) { db ->
        val s = sql.trim().replace(Regex(";\\s*$"), "")
        require(Regex("^(select|with)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) && !s.contains(';')) { "READ_ONLY" }
        val max = limit.coerceIn(1, 500)
        db.rawQuery(s, null).use { c ->
            val cols = c.columnNames.toList()
            val list = mutableListOf<List<Any?>>()
            var total = 0
            while (c.moveToNext()) { if (total < max) list += cols.indices.map { cell(c, it) }; total++ }
            fit(linkedMapOf("columns" to cols, "rows" to list, "total" to total, "truncated" to (total > max)))
        }
    }

    override fun write(op: String, table: String, rowid: Long?, values: Map<String, Any?>?): Map<String, Any?> = use(false) { db ->
        db.beginTransaction()
        try {
            val t = table(db, table)
            val cols = columns(db, t).map { it["name"] as String }.toSet()
            val v = values ?: emptyMap()
            v.keys.forEach { require(it in cols) { "NO_SUCH_COLUMN" } }
            fun row(id: Long): Map<String, Any?>? = db.rawQuery("SELECT * FROM ${q(t)} WHERE rowid = ?", arrayOf(id.toString())).use { c ->
                if (!c.moveToFirst()) null else c.columnNames.indices.associate { c.getColumnName(it) to cell(c, it) }
            }
            val args = v.values.map { if (it is Boolean) (if (it) 1 else 0) else it }.toTypedArray()
            val out = when (op) {
                "update" -> {
                    val before = row(rowid ?: throw IllegalArgumentException("NO_SUCH_ROW")) ?: throw IllegalArgumentException("NO_SUCH_ROW")
                    db.execSQL("UPDATE ${q(t)} SET ${v.keys.joinToString(", ") { "${q(it)} = ?" }} WHERE rowid = ?", args + rowid)
                    mapOf("op" to op, "table" to t, "rowid" to rowid, "before" to before, "after" to row(rowid))
                }
                "insert" -> {
                    db.execSQL("INSERT INTO ${q(t)} (${v.keys.joinToString(", ") { q(it) }}) VALUES (${v.keys.joinToString(", ") { "?" }})", args)
                    val id = db.rawQuery("SELECT last_insert_rowid()", null).use { it.moveToFirst(); it.getLong(0) }
                    mapOf("op" to op, "table" to t, "rowid" to id, "before" to null, "after" to row(id))
                }
                "delete" -> {
                    val before = row(rowid ?: throw IllegalArgumentException("NO_SUCH_ROW")) ?: throw IllegalArgumentException("NO_SUCH_ROW")
                    db.execSQL("DELETE FROM ${q(t)} WHERE rowid = ?", arrayOf<Any?>(rowid))
                    mapOf("op" to op, "table" to t, "rowid" to rowid, "before" to before, "after" to null)
                }
                else -> throw IllegalArgumentException("BAD_OP")
            }
            db.setTransactionSuccessful()
            out
        } finally {
            db.endTransaction()
        }
    }

    override val canAdmin: Boolean get() = true

    override fun writeMany(op: String, table: String, rowids: List<Long>?, values: Map<String, Any?>?): Map<String, Any?> = use(false) { db ->
        db.beginTransaction()
        try {
            val t = table(db, table)
            val cols = columns(db, t).map { it["name"] as String }.toSet()
            val v = values ?: emptyMap()
            v.keys.forEach { require(it in cols) { "NO_SUCH_COLUMN" } }
            val out: Map<String, Any?> = if (op == "truncate") {
                val n = db.compileStatement("DELETE FROM ${q(t)}").use { it.executeUpdateDelete() }
                mapOf("op" to op, "table" to t, "changed" to n)
            } else {
                val ids = (rowids ?: emptyList()).take(500)
                require(ids.isNotEmpty()) { "NO_SUCH_ROW" }
                val inList = ids.joinToString(", ") { "?" }
                val before = db.rawQuery("SELECT rowid AS __rowid, * FROM ${q(t)} WHERE rowid IN ($inList)", ids.map { it.toString() }.toTypedArray()).use { c ->
                    buildList { while (c.moveToNext()) add(c.columnNames.indices.associate { c.getColumnName(it) to cell(c, it) }) }
                }
                val n = when (op) {
                    "deleteMany" -> db.compileStatement("DELETE FROM ${q(t)} WHERE rowid IN ($inList)").use { st -> ids.forEachIndexed { i, id -> st.bindLong(i + 1, id) }; st.executeUpdateDelete() }
                    "updateMany" -> {
                        require(v.isNotEmpty()) { "BAD_OP" }
                        db.compileStatement("UPDATE ${q(t)} SET ${v.keys.joinToString(", ") { "${q(it)} = ?" }} WHERE rowid IN ($inList)").use { st ->
                            var i = 1
                            for (x in v.values) { when (x) { null -> st.bindNull(i); is Boolean -> st.bindLong(i, if (x) 1 else 0); is Long -> st.bindLong(i, x); is Int -> st.bindLong(i, x.toLong()); is Number -> st.bindDouble(i, x.toDouble()); else -> st.bindString(i, x.toString()) }; i++ }
                            ids.forEach { st.bindLong(i++, it) }
                            st.executeUpdateDelete()
                        }
                    }
                    else -> throw IllegalArgumentException("BAD_OP")
                }
                fit(linkedMapOf("op" to op, "table" to t, "changed" to n, "rows" to before.toMutableList()), 50000)
            }
            db.setTransactionSuccessful()
            out
        } finally {
            db.endTransaction()
        }
    }

    override fun exec(sql: String, limit: Int): Map<String, Any?> = use(false) { db ->
        val s = sql.trim().replace(Regex(";\\s*$"), "")
        require(s.isNotEmpty()) { "BAD_SQL" }
        db.beginTransaction()
        try {
            // A statement that returns rows (SELECT, PRAGMA, … RETURNING) gives them back; anything else says how many rows changed
            val returnsRows = Regex("^(select|with|pragma|explain)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) || Regex("\\breturning\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)
            val out = if (returnsRows) {
                val max = limit.coerceIn(1, 500)
                db.rawQuery(s, null).use { c ->
                    val cols = c.columnNames.toList()
                    val list = mutableListOf<List<Any?>>()
                    var total = 0
                    while (c.moveToNext()) { if (total < max) list += cols.indices.map { cell(c, it) }; total++ }
                    fit(linkedMapOf("columns" to cols, "rows" to list, "total" to total, "truncated" to (total > max)))
                }
            } else {
                db.execSQL(s)
                val n = db.rawQuery("SELECT changes()", null).use { it.moveToFirst(); it.getLong(0) }
                mapOf("columns" to emptyList<String>(), "rows" to emptyList<Any?>(), "total" to 0, "changed" to n)
            }
            db.setTransactionSuccessful()
            out
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private val IDENT = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")
        private fun q(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

        /** Values as JSON can carry them: long text is cut, blobs are described, never sent. */
        internal fun cell(c: Cursor, i: Int): Any? = when (c.getType(i)) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
            Cursor.FIELD_TYPE_BLOB -> "[blob ${c.getBlob(i).size} bytes]"
            else -> c.getString(i).let { if (it.length > 1000) it.take(1000) + "…" else it }
        }

        /** Keeps a result under the server's limit (64 KB) by dropping rows from the end. */
        @Suppress("UNCHECKED_CAST")
        internal fun fit(out: MutableMap<String, Any?>, max: Int = 60000): Map<String, Any?> {
            val rows = out["rows"] as? MutableList<Any?> ?: return out
            while (rows.isNotEmpty() && JSONObject(out as Map<*, *>).toString().length > max) {
                rows.subList(rows.size * 3 / 4, rows.size).clear()
                out["truncated"] = true
            }
            return out
        }
    }
}
