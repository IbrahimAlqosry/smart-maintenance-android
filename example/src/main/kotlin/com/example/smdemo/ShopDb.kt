package com.example.smdemo

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.ibrahimalqosry.smartmaintenance.SmOutcome
import io.github.ibrahimalqosry.smartmaintenance.android.SmSqliteBackup

/** The app's own SQLite database: a few invoices and the attempts to post them. */
class ShopDb private constructor(private val app: Context) : SQLiteOpenHelper(app, NAME, null, 1) {
    companion object {
        const val NAME = "demo_shop.db"
        @Volatile private var one: ShopDb? = null

        /** One per app (tests start a new app each time, so it belongs to the app it was made for). */
        fun get(c: Context): ShopDb {
            val app = c.applicationContext
            one?.takeIf { it.app === app }?.let { return it }
            return synchronized(this) { one?.takeIf { it.app === app } ?: ShopDb(app).also { one = it } }
        }
    }

    data class Invoice(val ref: String, val customer: String, val total: Double, val status: String)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE invoices (ref TEXT PRIMARY KEY, customer TEXT, total REAL, status TEXT)")
        db.execSQL("CREATE TABLE post_attempts (id INTEGER PRIMARY KEY AUTOINCREMENT, ref TEXT, at TEXT, error TEXT)")
        listOf(
            Invoice("INV-1001", "Al Noor Market", 1250.0, "posted"),
            Invoice("INV-1002", "Sahara Foods", 830.5, "posted"),
            Invoice("INV-1003", "Blue Sea Trading", 410.0, "draft"),
            Invoice("INV-1004", "Green Valley", 2290.0, "draft"),
            Invoice("INV-1005", "City Pharmacy", 615.75, "failed"),
        ).forEach { i ->
            db.insert("invoices", null, ContentValues().apply {
                put("ref", i.ref); put("customer", i.customer); put("total", i.total); put("status", i.status)
            })
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun all(): List<Invoice> = readableDatabase.rawQuery("SELECT ref, customer, total, status FROM invoices ORDER BY ref", null).use { c ->
        buildList { while (c.moveToNext()) add(Invoice(c.getString(0), c.getString(1), c.getDouble(2), c.getString(3))) }
    }

    fun count(): Int = readableDatabase.rawQuery("SELECT count(*) FROM invoices", null).use { it.moveToFirst(); it.getInt(0) }

    fun unsent(): List<String> = all().filter { it.status != "posted" }.map { it.ref }

    /** The post failed: the copy support opens in DB Studio shows the invoice as failed, with the attempt. */
    fun postFailed(ref: String, error: String) {
        writableDatabase.execSQL("UPDATE invoices SET status = 'failed' WHERE ref = ?", arrayOf(ref))
        writableDatabase.execSQL("INSERT INTO post_attempts (ref, at, error) VALUES (?, datetime('now'), ?)", arrayOf(ref, error))
    }
}

/**
 * What support may do with the local data, only in a help session the user allowed:
 * - QUERY_LOCAL_DATA with {"queryId":"unsent_invoices"} or {"queryId":"invoice_count"} (approved, read-only checks);
 * - CREATE_BACKUP: a consistent copy of the whole database, which support opens read-only in DB Studio.
 */
class ShopData(context: Context) : SmSqliteBackup(context, ShopDb.NAME, mapOf(
    "unsent_invoices" to { db ->
        db.rawQuery("SELECT ref FROM invoices WHERE status <> 'posted' ORDER BY ref", null).use { c ->
            val refs = buildList { while (c.moveToNext()) add(c.getString(0)) }
            mapOf("count" to refs.size, "refs" to refs) // references only, never customer content
        }
    },
    "invoice_count" to { db -> db.rawQuery("SELECT count(*) FROM invoices", null).use { it.moveToFirst(); mapOf("count" to it.getInt(0)) } },
)) {
    override fun query(queryId: String, params: Map<String, Any?>): SmOutcome {
        val r = super.query(queryId, params)
        // An unknown id says which ones exist, so support sees what to put in Parameters
        return if (r.code == "UNKNOWN_QUERY") SmOutcome.failed("UNKNOWN_QUERY", mapOf("queries" to listOf("unsent_invoices", "invoice_count"))) else r
    }
}
