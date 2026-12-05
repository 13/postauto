package app.postauto.core

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/** Platform SQLite: the system library on Android, a bundled build on desktop and iOS. */
expect fun defaultSqliteDriver(): SQLiteDriver

fun openSql(path: String, driver: SQLiteDriver = defaultSqliteDriver()): Sql = DriverSql(driver.open(path))

/**
 * [Sql] over one androidx.sqlite connection. A connection is not thread-safe, so every call holds a re-entrant
 * lock (a transaction keeps it for its whole block, nested queries from the same thread are fine).
 */
class DriverSql(private val conn: SQLiteConnection) : Sql {
    private val lock = reentrantLock()

    override fun execute(sql: String) = lock.withLock { conn.execSQL(sql) }

    override fun <T> query(sql: String, args: List<String>, row: (Row) -> T): List<T> = lock.withLock {
        conn.prepare(sql).use { st ->
            args.forEachIndexed { i, a -> st.bindText(i + 1, a) }
            val r = StatementRow(st)
            buildList { while (st.step()) add(row(r)) }
        }
    }

    override fun prepare(sql: String): Stmt = lock.withLock {
        val st = conn.prepare(sql)
        object : Stmt {
            override fun exec(vararg args: Any?) = lock.withLock {
                st.reset()
                st.clearBindings()
                args.forEachIndexed { i, a ->
                    when (a) {
                        null -> st.bindNull(i + 1)
                        is Int -> st.bindLong(i + 1, a.toLong())
                        is Long -> st.bindLong(i + 1, a)
                        is Double -> st.bindDouble(i + 1, a)
                        is ByteArray -> st.bindBlob(i + 1, a)
                        else -> st.bindText(i + 1, a.toString())
                    }
                }
                st.step()
                Unit
            }

            override fun close() = lock.withLock { st.close() }
        }
    }

    override fun <T> transaction(block: () -> T): T = lock.withLock {
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            block().also { conn.execSQL("COMMIT") }
        } catch (e: Throwable) {
            runCatching { conn.execSQL("ROLLBACK") }
            throw e
        }
    }

    override fun close() = lock.withLock { conn.close() }

    private class StatementRow(val st: SQLiteStatement) : Row {
        override fun int(i: Int) = st.getInt(i)
        override fun long(i: Int) = st.getLong(i)
        override fun double(i: Int) = st.getDouble(i)
        override fun str(i: Int): String? = if (st.isNull(i)) null else st.getText(i)
        override fun blob(i: Int): ByteArray? = if (st.isNull(i)) null else st.getBlob(i)
        override fun isNull(i: Int) = st.isNull(i)
    }
}
