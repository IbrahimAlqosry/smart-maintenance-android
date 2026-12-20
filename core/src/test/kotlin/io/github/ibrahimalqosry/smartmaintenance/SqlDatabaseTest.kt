package io.github.ibrahimalqosry.smartmaintenance

import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The app's own database layer, as an app would write it: here plain JDBC on SQLite. */
class JdbcExecutor(private val c: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")) : SmSqlExecutor {
    val seen = mutableListOf<String>()

    override fun query(sql: String, args: List<Any?>): SmSqlRows = c.prepareStatement(sql).use { st ->
        seen += sql
        args.forEachIndexed { i, v -> st.setObject(i + 1, v) }
        st.executeQuery().use { rs ->
            val md = rs.metaData
            val cols = (1..md.columnCount).map { md.getColumnLabel(it) }
            val rows = ArrayList<List<Any?>>()
            while (rs.next()) rows += (1..md.columnCount).map { rs.getObject(it) }
            SmSqlRows(cols, rows)
        }
    }

    override fun execute(sql: String, args: List<Any?>): Int = c.prepareStatement(sql).use { st ->
        seen += sql
        args.forEachIndexed { i, v -> st.setObject(i + 1, v) }
        st.executeUpdate()
    }

    override fun <T> transaction(block: () -> T): T {
        c.autoCommit = false
        try {
            return block().also { c.commit() }
        } catch (e: Throwable) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = true
        }
    }
}

class SqlDatabaseTest {
    private fun shop(): JdbcExecutor = JdbcExecutor().apply {
        execute("CREATE TABLE invoices (id INTEGER PRIMARY KEY, ref TEXT NOT NULL, total REAL, paid INTEGER DEFAULT 0)", emptyList())
        execute("INSERT INTO invoices (ref, total) VALUES ('INV-1', 10.5), ('INV-2', 20), ('INV-3', 30), ('INV-4', 40)", emptyList())
        execute("CREATE TABLE secrets (token TEXT)", emptyList())
        execute("CREATE TABLE room_master_table (id INTEGER, identity_hash TEXT)", emptyList())
    }

    @Test fun `browses and queries through the app's own executor, never a file`() {
        val ex = shop()
        val db = SmSqlDatabase(ex, hiddenTables = setOf("secrets"))
        @Suppress("UNCHECKED_CAST")
        val tables = db.schema()["tables"] as List<Map<String, Any?>>
        assertEquals(listOf("invoices"), tables.map { it["name"] }) // hidden and Room's own tables are not listed
        assertEquals(4L, tables[0]["rows"])
        val page = db.rows("invoices", 0, 2, "INV-3", null, false)
        assertEquals(1L, page["total"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(3L, ((page["rows"] as List<List<Any?>>)[0])[0])
        assertEquals(4, db.select("SELECT ref FROM invoices;", 2)["total"])
        assertEquals("NO_SUCH_TABLE", assertFailsWith<IllegalArgumentException> { db.rows("secrets", 0, 10, null, null, false) }.message)
        assertEquals("HIDDEN_TABLE", assertFailsWith<IllegalArgumentException> { db.select("SELECT * FROM secrets", 10) }.message)
        assertEquals("READ_ONLY", assertFailsWith<IllegalArgumentException> { db.select("DELETE FROM invoices", 10) }.message)
        assertTrue(ex.seen.isNotEmpty())
    }

    @Test fun `column filters must all match, together with the search`() {
        val db = SmSqlDatabase(shop())
        assertEquals(true, db.supportsFilters)
        assertEquals(1L, db.rows("invoices", 0, 50, null, null, false, mapOf("ref" to "-3"))["total"])
        assertEquals(1L, db.rows("invoices", 0, 50, "INV", null, false, mapOf("ref" to "2"))["total"])
        // An unknown column is ignored, never put into the SQL
        assertEquals(4L, db.rows("invoices", 0, 50, null, null, false, mapOf("x\"; DROP" to "1"))["total"])
        val (where, args) = smWhere(listOf("a", "b"), "x", mapOf("b" to "y", "c" to "z"))
        assertEquals(" WHERE (CAST(\"a\" AS TEXT) LIKE ? OR CAST(\"b\" AS TEXT) LIKE ?) AND CAST(\"b\" AS TEXT) LIKE ?", where)
        assertEquals(listOf("%x%", "%x%", "%y%"), args)
    }

    @Test fun `changes rows, many rows and any SQL in transactions`() {
        val db = SmSqlDatabase(shop())
        val up = db.write("update", "invoices", 1, mapOf("total" to 99.0, "paid" to true))
        @Suppress("UNCHECKED_CAST")
        assertEquals(10.5, (up["before"] as Map<String, Any?>)["total"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(1L, (up["after"] as Map<String, Any?>)["paid"])
        val ins = db.write("insert", "invoices", null, mapOf("ref" to "INV-5"))
        assertEquals(5L, ins["rowid"])
        assertEquals("NO_SUCH_COLUMN", assertFailsWith<IllegalArgumentException> { db.write("update", "invoices", 1, mapOf("nope" to 1)) }.message)
        // A failing insert leaves nothing behind
        assertFailsWith<Exception> { db.write("insert", "invoices", null, mapOf("total" to 1)) }
        assertEquals(5L, (db.schema()["tables"] as List<*>).let { (it[0] as Map<*, *>)["rows"] })

        assertEquals(2, db.writeMany("updateMany", "invoices", listOf(1L, 2L, 2L), mapOf("paid" to 1))["changed"])
        assertEquals(2, db.writeMany("deleteMany", "invoices", listOf(3L, 4L, 99L), null)["changed"])
        assertEquals(0, db.exec("CREATE TABLE tags (name TEXT);", 10)["changed"])
        assertEquals(3, db.exec("INSERT INTO tags VALUES ('a'), ('b'), ('c')", 10)["changed"])
        assertEquals(3, db.exec("SELECT * FROM tags", 10)["total"])
        assertEquals(3, db.writeMany("truncate", "tags", null, null)["changed"])
        assertTrue(db.canAdmin)
    }

    @Test fun `the app decides what may run`() {
        val readOnly = SmSqlDatabase(shop(), allowChanges = false)
        assertFalse(readOnly.canAdmin)
        assertEquals("READ_ONLY", assertFailsWith<IllegalArgumentException> { readOnly.write("delete", "invoices", 1, null) }.message)
        assertEquals("READ_ONLY", assertFailsWith<IllegalArgumentException> { readOnly.exec("DELETE FROM invoices", 10) }.message)

        val noSql = SmSqlDatabase(shop(), allowAnySql = false)
        assertFalse(noSql.canAdmin)
        assertEquals("invoices", noSql.write("delete", "invoices", 1, null)["table"])
        assertEquals("READ_ONLY", assertFailsWith<IllegalArgumentException> { noSql.writeMany("truncate", "invoices", null, null) }.message)

        val seen = mutableListOf<SmSqlRequest>()
        val guarded = SmSqlDatabase(shop(), guard = { r -> seen += r; if (r.op == "truncate" || r.sql?.contains("DROP", true) == true) "NOT_ALLOWED" else null })
        assertEquals("NOT_ALLOWED", assertFailsWith<IllegalArgumentException> { guarded.writeMany("truncate", "invoices", null, null) }.message)
        assertEquals("NOT_ALLOWED", assertFailsWith<IllegalArgumentException> { guarded.exec("DROP TABLE invoices", 10) }.message)
        assertEquals(4L, guarded.rows("invoices", 0, 10, null, null, false)["total"])
        assertEquals(listOf("DB_WRITE", "DB_EXEC", "DB_ROWS"), seen.map { it.command })
    }

    @Test fun `texts follow the app's language and can be replaced`() {
        SmTexts.use("ar")
        assertEquals("ar", SmTexts.current.language)
        assertTrue(SmTexts.current.rtl)
        assertEquals("إيقاف", SmTexts.current.stop)
        assertTrue(SmTexts.current.scope("screen.control").isNotEmpty())
        SmTexts.use("de") // not built in: English
        assertEquals("Stop", SmTexts.current.stop)
        SmTexts.use(SmTexts.forLanguage("fr").copy(bannerControl = "Notre équipe vous aide"))
        assertEquals("Notre équipe vous aide", SmTexts.current.bannerControl)
        assertEquals("Arrêter", SmTexts.current.stop)
        for (l in SmTexts.LANGUAGES) {
            val t = SmTexts.forLanguage(l)
            assertEquals(SM_SCOPE_TEXT.keys, t.scopes.keys, "every permission has words in $l")
            assertEquals("12 min".replace("min", "").trim(), t.minutes.format(12).filter { it.isDigit() })
        }
        SmTexts.use("en")
    }
}
