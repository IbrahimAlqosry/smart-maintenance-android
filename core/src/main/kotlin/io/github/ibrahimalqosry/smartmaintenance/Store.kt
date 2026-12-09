// The local store: the event queue, the command journal and recent logs. It works offline; nothing here waits for the
// network. The SQL is the same on every platform; [SmSql] is the small piece each platform provides (Android's SQLite,
// or JDBC on a server or in tests).
package io.github.ibrahimalqosry.smartmaintenance

import java.time.Instant

/** A SQLite connection. Arguments are String, Long, Int or null. */
interface SmSql {
    fun exec(sql: String, args: List<Any?> = emptyList())

    /** Rows as column → value (String, Long or null). */
    fun query(sql: String, args: List<Any?> = emptyList()): List<Map<String, Any?>>

    /** Number of rows the last INSERT/UPDATE/DELETE changed. */
    fun changes(): Int

    fun <T> transaction(body: () -> T): T

    fun close()
}

/** Higher = kept longer and sent first. */
fun priorityOf(e: Map<String, Any?>): Int {
    val type = e["type"]
    val sev = e["severity"]
    if (type == "crash" || sev == "fatal" || e["businessImpact"] == "data_loss") return 3
    if (type == "business_error" || type == "error" || sev == "error") return 2
    if (sev == "warning" || type == "sync") return 1
    return 0
}

class QueuedEvent(val id: String, val json: String, val bytes: Int)

class JournalEntry(
    val id: String,
    val type: String,
    /** running (written before it ran), done (result stored, not yet on the server), sent */
    val state: String,
    val status: String?,
    val code: String?,
    val result: String?,
)

class SmStore(private val db: SmSql, private val limitBytes: Long = 20L * 1024 * 1024) {
    init {
        db.exec("CREATE TABLE IF NOT EXISTS queue (id TEXT PRIMARY KEY, priority INTEGER NOT NULL, bytes INTEGER NOT NULL, body TEXT NOT NULL, created INTEGER NOT NULL)")
        db.exec("CREATE INDEX IF NOT EXISTS queue_order ON queue (priority DESC, created)")
        db.exec("CREATE TABLE IF NOT EXISTS journal (id TEXT PRIMARY KEY, type TEXT NOT NULL, state TEXT NOT NULL, status TEXT, code TEXT, result TEXT, created INTEGER NOT NULL)")
        db.exec("CREATE TABLE IF NOT EXISTS logs (n INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, level TEXT NOT NULL, message TEXT NOT NULL)")
        db.exec("CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
    }

    private var seq = 0L

    /** Microseconds, strictly increasing, so events keep their order even within one millisecond. */
    private fun stamp(): Long = synchronized(this) {
        seq = maxOf(seq + 1, System.currentTimeMillis() * 1000)
        seq
    }

    // ---------------------------------------------------------------- queue

    /** The queue's size as far as we know: never below the real size (removals only lower it); -1 = not known yet. */
    private var knownBytes = -1L

    /** Adds an event; over the limit, the least important (then oldest) go first. Returns how many were dropped. */
    fun enqueue(event: Map<String, Any?>): Int = enqueueAll(listOf(event))

    /** Adds events in one write (one commit to the disk for a burst of errors, not one each). */
    fun enqueueAll(events: List<Map<String, Any?>>): Int = synchronized(this) {
        if (events.isEmpty()) return 0
        val rows = events.map { e ->
            val body = Json.stringify(e)
            listOf(e["eventId"]?.toString(), priorityOf(e), body.toByteArray(Charsets.UTF_8).size, body, stamp())
        }
        db.transaction {
            for (r in rows) db.exec("INSERT OR IGNORE INTO queue (id, priority, bytes, body, created) VALUES (?, ?, ?, ?, ?)", r)
            val added = rows.sumOf { (it[2] as Int).toLong() }
            if (knownBytes >= 0 && knownBytes + added <= limitBytes) {
                knownBytes += added
                return@transaction 0
            }
            var total = num(db.query("SELECT COALESCE(SUM(bytes), 0) AS b FROM queue").first()["b"])
            var dropped = 0
            while (total > limitBytes) {
                val victim = db.query("SELECT id, bytes FROM queue ORDER BY priority ASC, created ASC LIMIT 1").firstOrNull() ?: break
                db.exec("DELETE FROM queue WHERE id = ?", listOf(victim["id"]))
                total -= num(victim["bytes"])
                dropped++
            }
            if (dropped > 0) set("dropped", ((get("dropped")?.toLongOrNull() ?: 0) + dropped).toString())
            knownBytes = total
            dropped
        }
    }

    /** The next batch: most important first, within the server's limits. */
    fun batch(maxEvents: Int = 100, maxBytes: Int = 256 * 1024): List<QueuedEvent> {
        val rows = db.query("SELECT id, bytes, body FROM queue ORDER BY priority DESC, created ASC LIMIT ?", listOf(maxEvents))
        val out = ArrayList<QueuedEvent>()
        var size = 16L
        for (r in rows) {
            val b = num(r["bytes"])
            if (out.isNotEmpty() && size + b + 1 > maxBytes) break
            out.add(QueuedEvent(r["id"] as String, r["body"] as String, b.toInt()))
            size += b + 1
        }
        return out
    }

    /** Only after the server answered accepted, duplicate or a final rejection. */
    fun remove(ids: Collection<String>) {
        if (ids.isEmpty()) return
        db.exec("DELETE FROM queue WHERE id IN (${ids.joinToString(",") { "?" }})", ids.toList())
    }

    fun queueSize(): Pair<Long, Long> {
        val r = db.query("SELECT COUNT(*) AS n, COALESCE(SUM(bytes), 0) AS b FROM queue").first()
        return num(r["n"]) to num(r["b"])
    }

    fun droppedCount(): Long = get("dropped")?.toLongOrNull() ?: 0

    // ---------------------------------------------------------------- command journal

    fun journal(id: String): JournalEntry? =
        db.query("SELECT * FROM journal WHERE id = ?", listOf(id)).firstOrNull()?.let(::entry)

    /** Written BEFORE running: if the app dies while running, the command is reported as unknown, never run twice. */
    fun journalStart(id: String, type: String): Boolean {
        db.exec(
            "INSERT OR IGNORE INTO journal (id, type, state, created) VALUES (?, ?, 'running', ?)",
            listOf(id, type, System.currentTimeMillis()),
        )
        return db.changes() > 0
    }

    fun journalDone(id: String, status: String, code: String?, resultJson: String?) =
        db.exec("UPDATE journal SET state = 'done', status = ?, code = ?, result = ? WHERE id = ?", listOf(status, code, resultJson, id))

    fun journalSent(id: String) = db.exec("UPDATE journal SET state = 'sent' WHERE id = ?", listOf(id))

    /** Results that never reached the server (sent again, never run again). */
    fun unsent(): List<JournalEntry> = db.query("SELECT * FROM journal WHERE state <> 'sent' ORDER BY created").map(::entry)

    /** Old journal entries are no longer needed after 30 days; the log keeps its last 1000 lines. */
    fun prune() {
        db.exec("DELETE FROM journal WHERE state = 'sent' AND created < ?", listOf(System.currentTimeMillis() - 30L * 86_400_000))
        db.exec("DELETE FROM logs WHERE n <= (SELECT MAX(n) FROM logs) - 1000")
    }

    // ---------------------------------------------------------------- logs and settings

    fun log(level: String, message: String) {
        db.exec(
            "INSERT INTO logs (at, level, message) VALUES (?, ?, ?)",
            listOf(System.currentTimeMillis(), level, if (message.length > 2000) message.substring(0, 2000) else message),
        )
    }

    fun logs(limit: Int = 200, level: String? = null): List<Map<String, Any?>> {
        val rows = if (level == null) {
            db.query("SELECT at, level, message FROM logs ORDER BY n DESC LIMIT ?", listOf(limit))
        } else {
            db.query("SELECT at, level, message FROM logs WHERE level = ? ORDER BY n DESC LIMIT ?", listOf(level, limit))
        }
        return rows.reversed().map {
            mapOf("at" to Instant.ofEpochMilli(num(it["at"])).toString(), "level" to it["level"], "message" to it["message"])
        }
    }

    fun get(k: String): String? = db.query("SELECT v FROM kv WHERE k = ?", listOf(k)).firstOrNull()?.get("v") as String?

    fun set(k: String, v: String) = db.exec("INSERT OR REPLACE INTO kv (k, v) VALUES (?, ?)", listOf(k, v))

    fun close() = db.close()

    private fun num(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        else -> v?.toString()?.toLongOrNull() ?: 0
    }

    private fun entry(r: Map<String, Any?>) = JournalEntry(
        r["id"] as String,
        r["type"] as String,
        r["state"] as String,
        r["status"] as String?,
        r["code"] as String?,
        r["result"] as String?,
    )
}

/** Where the installation id and token are kept. Android: [AndroidSecrets] (Keystore). */
interface SmSecrets {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}

/** For tests, and for servers where the token should only live while the process runs. */
class SmMemorySecrets : SmSecrets {
    val values = HashMap<String, String>()
    override fun read(key: String) = synchronized(values) { values[key] }
    override fun write(key: String, value: String) { synchronized(values) { values[key] = value } }
    override fun delete(key: String) { synchronized(values) { values.remove(key) } }
}
