// Public types: configuration, the adapters an app implements, and what the SDK reports.
package io.github.ibrahimalqosry.smartmaintenance

import java.time.Instant

const val SDK_VERSION = "0.4.1"

/** Commands this SDK knows, with the scope the user must allow for each (same table as the server). */
val SM_COMMAND_SCOPES: Map<String, String> = linkedMapOf(
    "GET_APP_HEALTH" to "health.read",
    "GET_LOGS" to "logs.read",
    "QUERY_LOCAL_DATA" to "db.read",
    "DB_TABLES" to "db.read",
    "DB_SCHEMA" to "db.read",
    "DB_ROWS" to "db.read",
    "DB_SELECT" to "db.read",
    "DB_WRITE" to "db.write",
    "DB_EXEC" to "db.write",
    "CREATE_BACKUP" to "backup.create",
    "RETRY_DOCUMENT" to "sync.retry",
    "EXECUTE_REPAIR" to "repair.execute",
)

/** Screen sharing, offered while a [SmScreenHost] is set (the Android module sets one): support sees this app, and
 *  with control taps and types in it. */
val SM_SCREEN_SCOPES: Map<String, String> = linkedMapOf(
    "SCREEN_VIEW" to "screen.view",
    "SCREEN_CONTROL" to "screen.control",
)

/** What the user can allow, with the words shown in the "Get help" screen. */
val SM_SCOPE_TEXT: Map<String, String> = linkedMapOf(
    "health.read" to "See the app’s health (version, storage, queue)",
    "logs.read" to "Read the app’s recent logs",
    "db.read" to "Look at this app’s data on this device (read-only)",
    "db.write" to "Change data in this app for me (a backup is taken first)",
    "backup.create" to "Take a backup of the local data",
    "sync.retry" to "Send stuck documents again",
    "repair.execute" to "Run an approved repair",
    "screen.view" to "See this app’s screen (passwords stay hidden)",
    "screen.control" to "Tap and type in this app for me",
)

class SmConfig @JvmOverloads constructor(
    /** `https://qosristudio-site.vercel.app/api/sm` */
    val baseUrl: String,
    /** android, ios, web, windows, macos, linux, server */
    val platform: String,
    /**
     * Returns an enrolment token (`smb_…`) from YOUR backend, after the user signed in. Return null when not signed in
     * yet: the SDK keeps queueing locally and asks again later. Called on the SDK's background thread: it may block.
     */
    val enrol: SmEnrol,
    /** online, offline or hybrid */
    val mode: String = "online",
    val version: String? = null,
    val build: String? = null,
    /**
     * Commands this build can run. The server never sends one that isn't listed. Add QUERY_LOCAL_DATA, CREATE_BACKUP
     * or EXECUTE_REPAIR only with a [localData] adapter, and RETRY_DOCUMENT only with a [sync] adapter.
     */
    val capabilities: List<String> = listOf("GET_APP_HEALTH", "GET_LOGS"),
    val localData: SmLocalDataAdapter? = null,
    val sync: SmSyncAdapter? = null,
    /** Extra health facts for GET_APP_HEALTH and the heartbeat (no personal data). */
    val health: SmHealth? = null,
    /** The queue's size limit. When full, the least important events are dropped first (and counted). */
    val queueBytes: Long = 20L * 1024 * 1024,
    /** Report uncaught exceptions as crashes (the app's own handler still runs afterwards). */
    val captureUncaught: Boolean = true,
    /**
     * A name support recognises for this device, like "Front desk tablet". Default: the device's own name from its
     * settings (Android 7.1 and later), or the computer's name on a server.
     */
    val deviceName: String? = null,
    /**
     * Your own serial number or asset tag for this device, shown in Care. Android 10 and later doesn't give apps the
     * hardware serial, so pass it when your app knows it: from device management, or a terminal vendor's SDK.
     */
    val serial: String? = null,
    /**
     * Optional: anything more support should see about this device, like `mapOf("branch" to "Aden")`. Up to 12 short
     * texts. Never secrets: keys that look like them are dropped.
     */
    val deviceDetails: Map<String, String>? = null,
)

fun interface SmEnrol {
    fun token(): String?
}

fun interface SmHealth {
    fun facts(): Map<String, Any?>
}

/** How a command went. UNKNOWN = the app was interrupted after a change and can't tell whether it was applied. */
enum class SmStatus { SUCCEEDED, FAILED, UNKNOWN;

    val wire: String get() = name.lowercase()
}

class SmOutcome(val status: SmStatus, val code: String? = null, val result: Any? = null) {
    companion object {
        @JvmStatic @JvmOverloads
        fun ok(result: Any? = null) = SmOutcome(SmStatus.SUCCEEDED, null, result)

        @JvmStatic @JvmOverloads
        fun failed(code: String, result: Any? = null) = SmOutcome(SmStatus.FAILED, code, result)

        @JvmStatic
        fun unknown(code: String) = SmOutcome(SmStatus.UNKNOWN, code)
    }
}

/** Read-only checks, backups and repairs on the app's own local data. The app decides what each id means. */
interface SmLocalDataAdapter {
    /** QUERY_LOCAL_DATA: one of the app's own, pre-approved read-only queries. Counts and references, never content. */
    fun query(queryId: String, params: Map<String, Any?>): SmOutcome = SmOutcome.failed("NOT_SUPPORTED")

    /** CREATE_BACKUP: a consistent copy of the local database, up to 20 MB. Uploaded in parts with a checksum. */
    fun backup(): ByteArray? = null

    /** EXECUTE_REPAIR: a repair the app ships with. Take a backup and check before and after; refuse unknown ids. */
    fun repair(repairId: String, params: Map<String, Any?>): SmOutcome = SmOutcome.failed("NOT_SUPPORTED")

    /** The App database tab in Care (DB_SCHEMA, DB_ROWS, DB_SELECT, DB_WRITE). `SmSqliteBackup` gives one for its
     *  SQLite file. Null: the app has no database support may browse. */
    fun database(): SmDatabase? = null
}

/** What the App database tab does on the app's data. Bad names or rows: throw IllegalArgumentException(code). */
interface SmDatabase {
    /** {tables: [{name, columns: [{name, type, pk, notNull}], rows, rowid}]} */
    fun schema(): Map<String, Any?>
    /** Only the table names for the App database tab's list: {tables: [{name}]}. The built-in adapters run one query
     *  (`SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name`); for your own
     *  adapter it comes from [schema] unless you override it. */
    fun tableList(): Map<String, Any?> =
        mapOf("tables" to ((schema()["tables"] as? List<*>) ?: emptyList<Any?>()).mapNotNull { (it as? Map<*, *>)?.get("name")?.let { n -> mapOf("name" to n.toString()) } })
    /** A page of rows; each row starts with its rowid. {table, columns, rows, total, offset, truncated?} */
    fun rows(table: String, offset: Int, limit: Int, search: String?, orderBy: String?, desc: Boolean): Map<String, Any?>
    /** One read-only query. {columns, rows, total, truncated?} */
    fun select(sql: String, limit: Int): Map<String, Any?>
    /** One change (update, insert or delete) with the row before and after. */
    fun write(op: String, table: String, rowid: Long?, values: Map<String, Any?>?): Map<String, Any?>
    /** Many rows: deleteMany or updateMany (rowids, up to 500), or truncate (every row). {op, table, changed, rows?} */
    fun writeMany(op: String, table: String, rowids: List<Long>?, values: Map<String, Any?>?): Map<String, Any?> = throw IllegalArgumentException("NOT_SUPPORTED")
    /** DB_EXEC: one SQL statement of any kind. {columns, rows, total, changed?} */
    fun exec(sql: String, limit: Int): Map<String, Any?> = throw IllegalArgumentException("NOT_SUPPORTED")
    /** Whether [exec] and [writeMany] work (DB_EXEC is only offered then). */
    val canAdmin: Boolean get() = false
    /** A page of rows where each column in [filters] must contain its text too (the filter box under each column name). */
    fun rows(table: String, offset: Int, limit: Int, search: String?, orderBy: String?, desc: Boolean, filters: Map<String, String>?): Map<String, Any?> =
        rows(table, offset, limit, search, orderBy, desc)
    /** Whether the [rows] with filters really filters (the built-in databases do). */
    val supportsFilters: Boolean get() = false
}

/** A change to the app's data that support wants to make. The user is asked before it runs; nothing changes unless they allow it. */
data class SmChange(
    /** DB_WRITE or DB_EXEC. */
    val type: String,
    /** update, insert, delete, updateMany, deleteMany or truncate (DB_WRITE). */
    val op: String? = null,
    val table: String? = null,
    /** How many rows (many-row changes). */
    val count: Int? = null,
    /** The SQL (DB_EXEC). */
    val sql: String? = null,
)

/** The app's sync engine stays the owner of its documents. */
interface SmSyncAdapter {
    /** Every failed document now (`complete = true`), references and error codes only. */
    fun report(): SmSyncReport

    /** RETRY_DOCUMENT: send it again with the document's own fixed idempotency key. */
    fun retry(documentRef: String, documentType: String?): SmOutcome
}

class SmSyncReport @JvmOverloads constructor(
    val pendingCount: Int,
    val failedCount: Int,
    val lastSuccessAt: Instant? = null,
    val documents: List<SmSyncDocument> = emptyList(),
    val complete: Boolean = true,
) {
    fun toJson(): Map<String, Any?> = buildMap {
        put("pendingCount", pendingCount)
        put("failedCount", failedCount)
        lastSuccessAt?.let { put("lastSuccessAt", it.toString()) }
        put("complete", complete)
        put("documents", documents.map { it.toJson() })
    }
}

class SmSyncDocument @JvmOverloads constructor(
    val ref: String,
    val type: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
    val dependsOn: List<String> = emptyList(),
) {
    fun toJson(): Map<String, Any?> = buildMap {
        put("ref", ref)
        put("type", type)
        put("errorCode", errorCode)
        put("message", message)
        if (dependsOn.isNotEmpty()) put("dependsOn", dependsOn)
    }
}

/** The state of a help session, as the "Get help" screen shows it. */
data class SmSession(
    val id: String,
    /** requested, claimed, active, revoked, closed, expired */
    val state: String,
    val scopes: List<String>,
    val minutes: Int,
    val code: String? = null,
    val codeExpiresAt: Instant? = null,
    val expiresAt: Instant? = null,
    val operatorName: String? = null,
) {
    val open: Boolean get() = state == "requested" || state == "claimed" || state == "active"
}

/** One picture of the app: PNG or JPEG bytes in base64, already with password fields and private views painted black. */
class SmFrame(val base64: String, val mime: String, val width: Int, val height: Int)

/**
 * What the platform does for screen sharing. The Android module provides one ([SmartMaintenance.screenHost]); the
 * SDK calls it on its own thread, about once a second while support watches.
 */
interface SmScreenHost {
    /** A picture of the app as it is now, at most [maxWidth] pixels wide (support picks Fast, 320, or Sharp, 540; smaller
     *  is quicker), or null if there is nothing to show. */
    fun capture(maxWidth: Int): SmFrame?

    /**
     * Plays one input from support. `t` is tap / long_press {x, y}, scroll {x, y, dy}, swipe {x, y, x2, y2, ms, hold},
     * touch {p, x, y, d} (see [liveTouch]), text {text} or key {key: back,
     * enter, backspace}. x, y and dy are fractions of the picture (0..1; dy -1..1, positive drags down). Never type into
     * a password field.
     */
    fun play(input: Map<String, Any?>)

    /** True when [play] follows support's mouse live: touch {p: down, move, up; x, y; d = ms since the last one}. */
    val liveTouch: Boolean get() = false

    /** Show (or hide) the "Support can see this app" banner with a Stop button that calls [onStop]. */
    fun status(watching: Boolean, control: Boolean, onStop: Runnable)

    /** The bar over the app: [session] a session runs (End session calls [onEnd]); [sharing] the screen is shared too
     *  (Stop sharing calls [onStopSharing], which ends only the sharing). By default it falls back to [status]. */
    fun session(session: Boolean, sharing: Boolean, control: Boolean, onStopSharing: Runnable, onEnd: Runnable) =
        status(sharing, control, onStopSharing)

    /** Asks the user about [change] over the app and waits up to [timeoutMs]: true allow, false refuse, null no answer /
     *  can't ask. Called on the SDK's background thread. */
    fun ask(change: SmChange, timeoutMs: Long): Boolean? = null
}

fun interface SmSessionListener {
    fun changed(session: SmSession?)
}

/** Screen sharing: [watching] support sees the app now; [control] they may also tap and type. */
fun interface SmScreenListener {
    fun changed(watching: Boolean, control: Boolean)
}

/** Called on the SDK's background thread with the answer, or the error. */
fun interface SmCallback<T> {
    fun done(value: T?, error: Exception?)
}
