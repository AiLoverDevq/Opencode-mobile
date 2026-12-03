package dev.openport.harness.engine

import java.sql.Connection
import java.sql.DriverManager

/** SQLite real na JVM (xerial sqlite-jdbc), só para testes. No Android o app usa SQLiteDatabase. */
class JdbcSqlDriver(path: String) : SqlDriver, AutoCloseable {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:$path").apply {
        createStatement().use { it.execute("PRAGMA journal_mode=WAL"); it.execute("PRAGMA synchronous=FULL") }
    }
    private var depth = 0

    override fun execute(sql: String, args: List<Any?>) {
        conn.prepareStatement(sql).use { st -> bind(st, args); st.execute() }
    }

    override fun query(sql: String, args: List<Any?>): List<Map<String, Any?>> =
        conn.prepareStatement(sql).use { st ->
            bind(st, args)
            st.executeQuery().use { rs ->
                val md = rs.metaData
                val rows = ArrayList<Map<String, Any?>>()
                while (rs.next()) {
                    rows += (1..md.columnCount).associate { i ->
                        md.getColumnLabel(i) to when (val v = rs.getObject(i)) { is Int -> v.toLong(); else -> v }
                    }
                }
                rows
            }
        }

    override fun <T> transaction(block: () -> T): T {
        if (depth > 0) { depth++; try { return block() } finally { depth-- } }
        conn.autoCommit = false
        depth = 1
        try {
            val r = block()
            conn.commit()
            return r
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        } finally {
            depth = 0
            conn.autoCommit = true
        }
    }

    private fun bind(st: java.sql.PreparedStatement, args: List<Any?>) {
        args.forEachIndexed { i, v ->
            when (v) {
                null -> st.setNull(i + 1, java.sql.Types.NULL)
                is Int -> st.setLong(i + 1, v.toLong())
                is Long -> st.setLong(i + 1, v)
                is Double -> st.setDouble(i + 1, v)
                else -> st.setString(i + 1, v.toString())
            }
        }
    }

    override fun close() = conn.close()
}
