package io.github.ibrahimalqosry.smartmaintenance

import java.sql.Connection
import java.sql.DriverManager

/** SQLite through JDBC, for tests (and usable on a JVM server). */
class JdbcSql(url: String = "jdbc:sqlite::memory:") : SmSql {
    private val c: Connection = DriverManager.getConnection(url)
    private var last = 0

    @Synchronized
    override fun exec(sql: String, args: List<Any?>) {
        c.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, v -> st.setObject(i + 1, v) }
            st.execute()
            last = st.updateCount.coerceAtLeast(0)
        }
    }

    @Synchronized
    override fun query(sql: String, args: List<Any?>): List<Map<String, Any?>> =
        c.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, v -> st.setObject(i + 1, v) }
            st.executeQuery().use { rs ->
                val out = ArrayList<Map<String, Any?>>()
                val md = rs.metaData
                while (rs.next()) {
                    out.add((1..md.columnCount).associate { i ->
                        md.getColumnLabel(i) to when (val v = rs.getObject(i)) { is Int -> v.toLong(); else -> v }
                    })
                }
                out
            }
        }

    @Synchronized
    override fun changes() = last

    @Synchronized
    override fun <T> transaction(body: () -> T): T {
        c.autoCommit = false
        try {
            val r = body()
            c.commit()
            return r
        } catch (e: Throwable) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = true
        }
    }

    @Synchronized
    override fun close() = c.close()
}
