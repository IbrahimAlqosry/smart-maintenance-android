// The App database tab on Room, SQLCipher for Room, or any androidx SupportSQLiteDatabase: the SDK runs each statement
// through the app's own open database, so the app keeps its connection, threads and encryption key.
package io.github.ibrahimalqosry.smartmaintenance.android

import android.database.Cursor
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.ibrahimalqosry.smartmaintenance.SmSqlExecutor
import io.github.ibrahimalqosry.smartmaintenance.SmSqlRows

/**
 * ```kotlin
 * override fun database() = SmSqlDatabase(SmSupportSqlExecutor { AppDatabase.get(context).openHelper.writableDatabase })
 * ```
 * Needs androidx.sqlite in the app (Room brings it). The SDK does not add it.
 */
class SmSupportSqlExecutor(private val db: () -> SupportSQLiteDatabase) : SmSqlExecutor {
    override fun query(sql: String, args: List<Any?>): SmSqlRows =
        db().query(SimpleSQLiteQuery(sql, args.map(::arg).toTypedArray())).use { it.toSmRows() }

    override fun execute(sql: String, args: List<Any?>): Int = db().compileStatement(sql).use { st ->
        args.forEachIndexed { i, v ->
            when (val a = arg(v)) {
                null -> st.bindNull(i + 1)
                is Long -> st.bindLong(i + 1, a)
                is Double -> st.bindDouble(i + 1, a)
                is ByteArray -> st.bindBlob(i + 1, a)
                else -> st.bindString(i + 1, a.toString())
            }
        }
        st.executeUpdateDelete()
    }

    override fun <T> transaction(block: () -> T): T {
        val d = db()
        d.beginTransaction()
        try {
            return block().also { d.setTransactionSuccessful() }
        } finally {
            d.endTransaction()
        }
    }

    private fun arg(v: Any?): Any? = when (v) {
        is Boolean -> if (v) 1L else 0L
        is Int, is Short, is Byte -> (v as Number).toLong()
        is Float -> v.toDouble()
        else -> v
    }
}

/** A cursor's rows as SQL results, for your own [SmSqlExecutor] (framework SQLiteDatabase, SQLCipher's own API…). */
fun Cursor.toSmRows(): SmSqlRows {
    val cols = columnNames.toList()
    val rows = ArrayList<List<Any?>>()
    while (moveToNext()) {
        rows.add(cols.indices.map { i ->
            when (getType(i)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_INTEGER -> getLong(i)
                Cursor.FIELD_TYPE_FLOAT -> getDouble(i)
                Cursor.FIELD_TYPE_BLOB -> getBlob(i)
                else -> getString(i)
            }
        })
    }
    return SmSqlRows(cols, rows)
}
