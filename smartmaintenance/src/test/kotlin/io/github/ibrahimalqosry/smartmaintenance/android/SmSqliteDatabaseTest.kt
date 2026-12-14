package io.github.ibrahimalqosry.smartmaintenance.android

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The App database tab on a real SQLite file: tables, pages of rows, read-only queries, one change at a time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmSqliteDatabaseTest {
    private lateinit var file: File
    private lateinit var sm: SmSqliteDatabase

    @Before
    fun setUp() {
        file = File(RuntimeEnvironment.getApplication().cacheDir, "shop-${System.nanoTime()}.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE invoices (ref TEXT PRIMARY KEY, customer TEXT, total REAL, status TEXT, pic BLOB)")
            for (i in 1..30) db.insert("invoices", null, ContentValues().apply {
                put("ref", "INV-$i"); put("customer", if (i == 7) "Aden Trading" else "C$i"); put("total", i * 10.5); put("status", "draft"); put("pic", byteArrayOf(1, 2, 3))
            })
        }
        sm = SmSqliteDatabase(file)
    }

    private fun throwsCode(code: String, block: () -> Unit) {
        try { block(); fail("expected $code") } catch (e: IllegalArgumentException) { assertEquals(code, e.message) }
    }

    @Test
    fun `schema lists tables, columns and row counts`() {
        @Suppress("UNCHECKED_CAST")
        val t = (sm.schema()["tables"] as List<Map<String, Any?>>).single()
        assertEquals("invoices", t["name"])
        assertEquals(30L, t["rows"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(listOf("ref", "customer", "total", "status", "pic"), (t["columns"] as List<Map<String, Any?>>).map { it["name"] })
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `rows - pages, search, order, rowid first, blobs described`() {
        val p = sm.rows("invoices", 10, 5, null, null, false)
        assertEquals(30L, p["total"])
        val rows = p["rows"] as List<List<Any?>>
        assertEquals(5, rows.size)
        assertEquals(11L, rows.first().first())
        assertEquals("[blob 3 bytes]", rows.first().last())
        assertEquals(1L, sm.rows("invoices", 0, 50, "aden", null, false)["total"])
        assertEquals("INV-30", (sm.rows("invoices", 0, 1, null, "total", true)["rows"] as List<List<Any?>>).single()[1])
        throwsCode("NO_SUCH_TABLE") { sm.rows("nope", 0, 5, null, null, false) }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `select is read-only`() {
        val r = sm.select("SELECT count(*) AS n FROM invoices WHERE total > 100;", 200)
        assertEquals(listOf("n"), r["columns"])
        assertEquals(listOf(listOf<Any?>(21L)), r["rows"])
        throwsCode("READ_ONLY") { sm.select("DELETE FROM invoices", 10) }
        throwsCode("READ_ONLY") { sm.select("SELECT 1; DELETE FROM invoices", 10) }
        // Even a statement that slips past the check can't write: the connection is read-only
        try { sm.select("WITH x AS (SELECT 1) UPDATE invoices SET status = 1", 10); fail("wrote") } catch (_: Exception) {}
        assertEquals(30L, sm.rows("invoices", 0, 1, "draft", null, false)["total"])
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `write - update, insert and delete one row, with the row before and after`() {
        val u = sm.write("update", "invoices", 3, mapOf("status" to "sent"))
        assertEquals("draft", (u["before"] as Map<String, Any?>)["status"])
        assertEquals("sent", (u["after"] as Map<String, Any?>)["status"])
        val i = sm.write("insert", "invoices", null, mapOf("ref" to "INV-99", "customer" to "New", "total" to 1))
        assertEquals("INV-99", (i["after"] as Map<String, Any?>)["ref"])
        val d = sm.write("delete", "invoices", 1, null)
        assertEquals("INV-1", (d["before"] as Map<String, Any?>)["ref"])
        assertNull(d["after"])
        assertEquals(30L, (sm.schema()["tables"] as List<Map<String, Any?>>).single()["rows"])
        throwsCode("NO_SUCH_COLUMN") { sm.write("update", "invoices", 3, mapOf("nope" to 1)) }
        throwsCode("NO_SUCH_ROW") { sm.write("delete", "invoices", 999, null) }
        assertTrue(file.exists())
    }
}
