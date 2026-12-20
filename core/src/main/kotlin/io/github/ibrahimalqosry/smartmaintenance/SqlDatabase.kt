// The App database tab through the app's own database layer: Room, SQLCipher, SQLDelight, a connection pool, an
// in-memory cache… The SDK never opens a file; it asks the app to run each statement, so the app keeps control of
// connections, threads, encryption keys and what may run.
package io.github.ibrahimalqosry.smartmaintenance


/**
 * Runs SQL for the App database tab on the app's own connection. Called on the SDK's background thread, one at a time.
 * Throw to refuse or fail: `IllegalArgumentException("NOT_ALLOWED")` shows support that code; anything else shows
 * DB_ERROR with its message.
 */
interface SmSqlExecutor {
    /** A statement that returns rows (SELECT, PRAGMA, … RETURNING). Cells: Long, Double, String, ByteArray or null. */
    fun query(sql: String, args: List<Any?>): SmSqlRows

    /** A statement that changes data or tables. Returns how many rows changed (0 for CREATE, ALTER, DROP…). */
    fun execute(sql: String, args: List<Any?>): Int

    /** Runs [block] in one transaction: all of it, or nothing if it throws. */
    fun <T> transaction(block: () -> T): T
}

/** Column names, then one list of cells per row in the same order. */
data class SmSqlRows(val columns: List<String>, val rows: List<List<Any?>>)

/** What support is about to do; [SmSqlGuard] sees it before anything runs. */
data class SmSqlRequest(
    /** DB_SCHEMA, DB_ROWS, DB_SELECT, DB_WRITE or DB_EXEC */
    val command: String,
    val table: String? = null,
    /** For DB_SELECT and DB_EXEC: the statement support typed. */
    val sql: String? = null,
    /** For DB_WRITE: update, insert, delete, deleteMany, updateMany or truncate. */
    val op: String? = null,
)

/** Your own rule, checked before each request runs. Return a code to refuse (support sees it), or null to allow. */
fun interface SmSqlGuard {
    fun check(request: SmSqlRequest): String?
}

/**
 * ```kotlin
 * override fun database() = SmSqlDatabase(myExecutor)                    // everything, when the user allows it
 * override fun database() = SmSqlDatabase(myExecutor, allowChanges = false) // look only
 * ```
 * [hiddenTables] are never listed and can't be opened or named in a query. [guard] may refuse anything else.
 */
open class SmSqlDatabase @JvmOverloads constructor(
    private val sql: SmSqlExecutor,
    /** Edit, add and delete rows (DB_WRITE). */
    private val allowChanges: Boolean = true,
    /** Any SQL and table changes (DB_EXEC), and many rows at once. */
    private val allowAnySql: Boolean = true,
    hiddenTables: Set<String> = emptySet(),
    private val guard: SmSqlGuard? = null,
) : SmDatabase {
    private val hidden = (hiddenTables + SYSTEM_TABLES).map { it.lowercase() }.toSet()

    override val canAdmin: Boolean get() = allowChanges && allowAnySql

    private fun checkGuard(r: SmSqlRequest) {
        guard?.check(r)?.let { throw IllegalArgumentException(it) }
    }

    /** A query may not name a hidden table. */
    private fun checkHidden(text: String) {
        val names = Regex("[A-Za-z_][A-Za-z0-9_]*").findAll(text.lowercase()).map { it.value }.toSet()
        if (names.any { it in hidden && it !in SYSTEM_TABLES }) throw IllegalArgumentException("HIDDEN_TABLE")
    }

    private fun tables(): List<String> = sql.query(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name", emptyList()
    ).rows.map { it[0].toString() }.filter { it.lowercase() !in hidden }

    private fun columns(table: String): List<Map<String, Any?>> = sql.query("PRAGMA table_info(${q(table)})", emptyList()).let { r ->
        val i = r.columns.withIndex().associate { it.value to it.index }
        r.rows.map { row ->
            mapOf("name" to row[i["name"] ?: 1].toString(), "type" to (row[i["type"] ?: 2]?.toString() ?: ""),
                "pk" to (num(row[i["pk"] ?: 5]) > 0), "notNull" to (num(row[i["notnull"] ?: 3]) == 1L))
        }
    }

    private fun table(name: String): String {
        require(IDENT.matches(name) && name in tables()) { "NO_SUCH_TABLE" }
        return name
    }

    private fun checkColumns(t: String, v: Map<String, Any?>) {
        val cols = columns(t).map { it["name"] as String }.toSet()
        v.keys.forEach { require(it in cols) { "NO_SUCH_COLUMN" } }
    }

    private fun one(sqlText: String, args: List<Any?> = emptyList()): Long = num(sql.query(sqlText, args).rows.firstOrNull()?.firstOrNull())

    private fun row(t: String, id: Long): Map<String, Any?>? = sql.query("SELECT * FROM ${q(t)} WHERE rowid = ?", listOf(id)).let { r ->
        r.rows.firstOrNull()?.let { row -> r.columns.indices.associate { r.columns[it] to cell(row[it]) } }
    }

    private fun page(r: SmSqlRows, max: Int): Map<String, Any?> {
        val list = r.rows.take(max).map { row -> row.map(::cell) }
        return fit(linkedMapOf("columns" to r.columns, "rows" to list.toMutableList<Any?>(), "total" to r.rows.size, "truncated" to (r.rows.size > max)))
    }

    private fun values(v: Map<String, Any?>?): Map<String, Any?> = (v ?: emptyMap()).mapValues { (_, x) -> if (x is Boolean) (if (x) 1L else 0L) else x }

    override fun tableList(): Map<String, Any?> {
        checkGuard(SmSqlRequest("DB_TABLES"))
        return mapOf("tables" to tables().map { mapOf("name" to it) })
    }

    override fun schema(): Map<String, Any?> {
        checkGuard(SmSqlRequest("DB_SCHEMA"))
        return mapOf("tables" to tables().map { t ->
            val ddl = sql.query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", listOf(t)).rows.firstOrNull()?.firstOrNull()?.toString() ?: ""
            mapOf("name" to t, "columns" to columns(t), "rows" to one("SELECT count(*) FROM ${q(t)}"), "rowid" to !ddl.uppercase().contains("WITHOUT ROWID"))
        })
    }

    override val supportsFilters: Boolean get() = true

    override fun rows(table: String, offset: Int, limit: Int, search: String?, orderBy: String?, desc: Boolean): Map<String, Any?> =
        rows(table, offset, limit, search, orderBy, desc, null)

    override fun rows(table: String, offset: Int, limit: Int, search: String?, orderBy: String?, desc: Boolean, filters: Map<String, String>?): Map<String, Any?> {
        checkGuard(SmSqlRequest("DB_ROWS", table = table))
        val t = table(table)
        val info = columns(t)
        val cols = info.map { it["name"] as String }
        val ddl = sql.query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", listOf(t)).rows.firstOrNull()?.firstOrNull()?.toString() ?: ""
        val (where, found) = smWhere(cols, search, filters)
        val args = found.toMutableList<Any?>()
        val order = if (orderBy != null && orderBy in cols) " ORDER BY ${q(orderBy)}${if (desc) " DESC" else ""}" else " ORDER BY rowid"
        val total = one("SELECT count(*) FROM ${q(t)}$where", args)
        val from = offset.coerceAtLeast(0)
        val r = sql.query("SELECT rowid AS __rowid, * FROM ${q(t)}$where$order LIMIT ${limit.coerceIn(1, 100)} OFFSET $from", args)
        val list = r.rows.map { row -> listOf<Any?>(num(row[0])) + row.drop(1).map(::cell) }
        return fit(linkedMapOf("table" to t, "columns" to cols, "rows" to list.toMutableList<Any?>(), "total" to total, "offset" to from,
            "schema" to mapOf("columns" to info, "rowid" to !ddl.uppercase().contains("WITHOUT ROWID"))))
    }

    override fun select(sql: String, limit: Int): Map<String, Any?> {
        val s = sql.trim().replace(Regex(";\\s*$"), "")
        checkGuard(SmSqlRequest("DB_SELECT", sql = s))
        require(Regex("^(select|with)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) && !s.contains(';')) { "READ_ONLY" }
        checkHidden(s)
        return page(this.sql.query(s, emptyList()), limit.coerceIn(1, 500))
    }

    override fun write(op: String, table: String, rowid: Long?, values: Map<String, Any?>?): Map<String, Any?> {
        checkGuard(SmSqlRequest("DB_WRITE", table = table, op = op))
        require(allowChanges) { "READ_ONLY" }
        return sql.transaction {
            val t = table(table)
            val v = values(values)
            checkColumns(t, v)
            val args = v.values.toList()
            when (op) {
                "update" -> {
                    val id = rowid ?: throw IllegalArgumentException("NO_SUCH_ROW")
                    val before = row(t, id) ?: throw IllegalArgumentException("NO_SUCH_ROW")
                    require(v.isNotEmpty()) { "BAD_OP" }
                    sql.execute("UPDATE ${q(t)} SET ${v.keys.joinToString(", ") { "${q(it)} = ?" }} WHERE rowid = ?", args + id)
                    mapOf("op" to op, "table" to t, "rowid" to id, "before" to before, "after" to row(t, id))
                }
                "insert" -> {
                    if (v.isEmpty()) sql.execute("INSERT INTO ${q(t)} DEFAULT VALUES", emptyList())
                    else sql.execute("INSERT INTO ${q(t)} (${v.keys.joinToString(", ") { q(it) }}) VALUES (${v.keys.joinToString(", ") { "?" }})", args)
                    val id = one("SELECT last_insert_rowid()")
                    mapOf("op" to op, "table" to t, "rowid" to id, "before" to null, "after" to row(t, id))
                }
                "delete" -> {
                    val id = rowid ?: throw IllegalArgumentException("NO_SUCH_ROW")
                    val before = row(t, id) ?: throw IllegalArgumentException("NO_SUCH_ROW")
                    sql.execute("DELETE FROM ${q(t)} WHERE rowid = ?", listOf(id))
                    mapOf("op" to op, "table" to t, "rowid" to id, "before" to before, "after" to null)
                }
                else -> throw IllegalArgumentException("BAD_OP")
            }
        }
    }

    override fun writeMany(op: String, table: String, rowids: List<Long>?, values: Map<String, Any?>?): Map<String, Any?> {
        checkGuard(SmSqlRequest("DB_WRITE", table = table, op = op))
        require(allowChanges && allowAnySql) { "READ_ONLY" }
        return sql.transaction {
            val t = table(table)
            val v = values(values)
            checkColumns(t, v)
            if (op == "truncate") {
                mapOf("op" to op, "table" to t, "changed" to sql.execute("DELETE FROM ${q(t)}", emptyList()))
            } else {
                val ids = (rowids ?: emptyList()).distinct().take(500)
                require(ids.isNotEmpty()) { "NO_SUCH_ROW" }
                val inList = ids.joinToString(", ") { "?" }
                val r = sql.query("SELECT rowid AS __rowid, * FROM ${q(t)} WHERE rowid IN ($inList)", ids)
                val before = r.rows.map { row -> r.columns.indices.associate { r.columns[it] to cell(row[it]) } }
                val n = when (op) {
                    "deleteMany" -> sql.execute("DELETE FROM ${q(t)} WHERE rowid IN ($inList)", ids)
                    "updateMany" -> {
                        require(v.isNotEmpty()) { "BAD_OP" }
                        sql.execute("UPDATE ${q(t)} SET ${v.keys.joinToString(", ") { "${q(it)} = ?" }} WHERE rowid IN ($inList)", v.values.toList() + ids)
                    }
                    else -> throw IllegalArgumentException("BAD_OP")
                }
                fit(linkedMapOf("op" to op, "table" to t, "changed" to n, "rows" to before.toMutableList<Any?>()), 50000)
            }
        }
    }

    override fun exec(sql: String, limit: Int): Map<String, Any?> {
        val s = sql.trim().replace(Regex(";\\s*$"), "")
        require(s.isNotEmpty()) { "BAD_SQL" }
        checkGuard(SmSqlRequest("DB_EXEC", sql = s))
        require(allowChanges && allowAnySql) { "READ_ONLY" }
        checkHidden(s)
        return this.sql.transaction {
            val returnsRows = Regex("^(select|with|pragma|explain)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) ||
                Regex("\\breturning\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)
            if (returnsRows) page(this.sql.query(s, emptyList()), limit.coerceIn(1, 500))
            else {
                val n = this.sql.execute(s, emptyList())
                // SQLite keeps the last change count through CREATE, ALTER, DROP…: only data statements report rows
                val data = Regex("^(insert|update|delete|replace)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)
                mapOf("columns" to emptyList<String>(), "rows" to emptyList<Any?>(), "total" to 0, "changed" to if (data) n else 0)
            }
        }
    }

    companion object {
        /** Tables of Android and Room themselves: never listed. */
        @JvmField val SYSTEM_TABLES = setOf("android_metadata", "room_master_table")
        private val IDENT = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")
        private fun q(name: String) = "\"" + name.replace("\"", "\"\"") + "\""
        private fun num(v: Any?): Long = when (v) { is Number -> v.toLong(); is String -> v.toLongOrNull() ?: 0; else -> 0 }

        /** Values as JSON can carry them: long text is cut, blobs are described, never sent. */
        @JvmStatic fun cell(v: Any?): Any? = when (v) {
            null -> null
            is ByteArray -> "[blob ${v.size} bytes]"
            is Int, is Short, is Byte -> (v as Number).toLong()
            is Float -> v.toDouble()
            is Long, is Double -> v
            is Boolean -> if (v) 1L else 0L
            else -> v.toString().let { if (it.length > 1000) it.take(1000) + "…" else it }
        }

        /** Keeps a result under the server's limit (64 KB) by dropping rows from the end. */
        @Suppress("UNCHECKED_CAST")
        internal fun fit(out: MutableMap<String, Any?>, max: Int = 60000): Map<String, Any?> {
            val rows = out["rows"] as? MutableList<Any?> ?: return out
            while (rows.isNotEmpty() && Json.stringify(out).length > max) {
                rows.subList(rows.size * 3 / 4, rows.size).clear()
                out["truncated"] = true
            }
            return out
        }
    }
}

/** The WHERE for the search box (any column) and the column filters (each must match); unknown columns are ignored. */
fun smWhere(cols: List<String>, search: String?, filters: Map<String, String>?): Pair<String, List<String>> {
    val parts = mutableListOf<String>()
    val args = mutableListOf<String>()
    fun q(n: String) = "\"" + n.replace("\"", "\"\"") + "\""
    if (!search.isNullOrEmpty()) {
        parts += "(" + cols.joinToString(" OR ") { "CAST(${q(it)} AS TEXT) LIKE ?" } + ")"
        repeat(cols.size) { args += "%$search%" }
    }
    filters?.forEach { (c, v) -> if (v.isNotEmpty() && c in cols) { parts += "CAST(${q(c)} AS TEXT) LIKE ?"; args += "%$v%" } }
    return (if (parts.isEmpty()) "" else " WHERE " + parts.joinToString(" AND ")) to args
}
