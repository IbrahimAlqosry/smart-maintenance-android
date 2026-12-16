package io.github.ibrahimalqosry.smartmaintenance.android

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.github.ibrahimalqosry.smartmaintenance.SmSqlDatabase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The App database tab through the app's own open database (what Room gives), not a file the SDK opens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmSupportSqlExecutorTest {
    private fun open(): SupportSQLiteDatabase {
        val cfg = SupportSQLiteOpenHelper.Configuration.builder(RuntimeEnvironment.getApplication())
            .name("room-${System.nanoTime()}.db")
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE invoices (id INTEGER PRIMARY KEY, ref TEXT NOT NULL, paid INTEGER DEFAULT 0)")
                    db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                    db.execSQL("INSERT INTO invoices (ref) VALUES ('INV-1'), ('INV-2'), ('INV-3')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build()
        return FrameworkSQLiteOpenHelperFactory().create(cfg).writableDatabase
    }

    @Test
    fun `browses and changes data through the app's connection`() {
        val conn = open()
        val db = SmSqlDatabase(SmSupportSqlExecutor { conn })
        @Suppress("UNCHECKED_CAST")
        val tables = db.schema()["tables"] as List<Map<String, Any?>>
        assertEquals(listOf("invoices"), tables.map { it["name"] })
        assertEquals(3L, tables[0]["rows"])
        val up = db.write("update", "invoices", 2, mapOf("paid" to true))
        @Suppress("UNCHECKED_CAST")
        assertEquals(1L, (up["after"] as Map<String, Any?>)["paid"])
        assertEquals(4L, db.write("insert", "invoices", null, mapOf("ref" to "INV-4"))["rowid"])
        assertEquals(2, db.writeMany("deleteMany", "invoices", listOf(1L, 3L), null)["changed"])
        assertEquals(0, db.exec("CREATE TABLE tags (name TEXT)", 10)["changed"])
        assertEquals(2, db.exec("INSERT INTO tags VALUES ('a'), ('b')", 10)["changed"])
        assertEquals(2, db.exec("SELECT * FROM tags", 10)["total"])
        conn.close()
    }
}
