// CREATE_BACKUP for apps that keep their data in SQLite: a consistent copy of the app's database file, which support
// can open read-only in QosriStudio's DB Studio. Only with the user's consent in a help session (backup.create).
package io.github.ibrahimalqosry.smartmaintenance.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.github.ibrahimalqosry.smartmaintenance.SmDatabase
import io.github.ibrahimalqosry.smartmaintenance.SmLocalDataAdapter
import io.github.ibrahimalqosry.smartmaintenance.SmOutcome
import java.io.File

/**
 * `localData = SmSqliteBackup(context, "shop.db")` and add "CREATE_BACKUP" to `capabilities`.
 *
 * The copy is taken with `VACUUM INTO` where the phone's SQLite has it (Android 11+), otherwise after folding the
 * write-ahead log into the file. Up to 20 MB (the server's limit). [queries] adds QUERY_LOCAL_DATA checks by id.
 *
 * It also gives Care's App database tab: add "DB_SCHEMA", "DB_ROWS", "DB_SELECT" (and "DB_WRITE" to let support
 * change rows when the user allows it) to `capabilities`. Override [database] to return null to turn it off.
 */
open class SmSqliteBackup @JvmOverloads constructor(
    private val context: Context,
    private val databaseName: String,
    private val queries: Map<String, (SQLiteDatabase) -> Any?> = emptyMap(),
) : SmLocalDataAdapter {
    private fun file(): File = if (databaseName.contains('/')) File(databaseName) else context.getDatabasePath(databaseName)

    override fun backup(): ByteArray? {
        val f = file()
        if (!f.exists()) return null
        val tmp = File(context.cacheDir, "sm-backup-${System.nanoTime()}.db")
        try {
            SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                try {
                    db.execSQL("VACUUM INTO ?", arrayOf(tmp.path))
                } catch (_: Exception) {
                    db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
                    f.copyTo(tmp, overwrite = true)
                }
            }
            if (tmp.length() > 20L * 1024 * 1024) return null
            return tmp.readBytes()
        } finally {
            tmp.delete()
        }
    }

    override fun database(): SmDatabase? = SmSqliteDatabase { file() }

    override fun query(queryId: String, params: Map<String, Any?>): SmOutcome {
        val q = queries[queryId] ?: return SmOutcome.failed("UNKNOWN_QUERY")
        return SQLiteDatabase.openDatabase(file().path, null, SQLiteDatabase.OPEN_READONLY).use { SmOutcome.ok(q(it)) }
    }
}
