package app.postauto.core

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/** JDBC-backed [Sql] for JVM tests. */
class JdbcSql(path: String = ":memory:") : Sql {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    override fun execute(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    override fun <T> query(sql: String, args: List<String>, row: (Row) -> T): List<T> =
        conn.prepareStatement(sql).use { ps ->
            args.forEachIndexed { i, a -> ps.setString(i + 1, a) }
            ps.executeQuery().use { rs ->
                val r = RsRow(rs)
                buildList { while (rs.next()) add(row(r)) }
            }
        }

    override fun prepare(sql: String): Stmt = object : Stmt {
        val ps: PreparedStatement = conn.prepareStatement(sql)
        override fun exec(vararg args: Any?) {
            args.forEachIndexed { i, a ->
                when (a) {
                    null -> ps.setNull(i + 1, java.sql.Types.NULL)
                    is Int -> ps.setInt(i + 1, a)
                    is Long -> ps.setLong(i + 1, a)
                    is Double -> ps.setDouble(i + 1, a)
                    else -> ps.setString(i + 1, a.toString())
                }
            }
            ps.executeUpdate()
        }
        override fun close() = ps.close()
    }

    override fun <T> transaction(block: () -> T): T {
        conn.autoCommit = false
        try {
            val r = block()
            conn.commit()
            return r
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        } finally {
            conn.autoCommit = true
        }
    }

    override fun close() = conn.close()

    private class RsRow(val rs: ResultSet) : Row {
        override fun int(i: Int) = rs.getInt(i + 1)
        override fun long(i: Int) = rs.getLong(i + 1)
        override fun double(i: Int) = rs.getDouble(i + 1)
        override fun str(i: Int): String? = rs.getString(i + 1)
        override fun isNull(i: Int): Boolean {
            rs.getObject(i + 1)
            return rs.wasNull()
        }
    }
}
