package app.postauto.core

/**
 * Minimal SQL abstraction so importer and queries run on Android (SQLiteDatabase) and on the JVM in tests (JDBC).
 * Bind only strings; integers are inlined into SQL by the callers (they are always trusted numbers).
 */
interface Sql : AutoCloseable {
    fun execute(sql: String)

    fun <T> query(sql: String, args: List<String> = emptyList(), row: (Row) -> T): List<T>

    /** Prepared INSERT/UPDATE executed many times inside a transaction. */
    fun prepare(sql: String): Stmt

    fun <T> transaction(block: () -> T): T
}

interface Row {
    fun int(i: Int): Int
    fun long(i: Int): Long
    fun double(i: Int): Double
    fun str(i: Int): String?
    fun blob(i: Int): ByteArray?
    fun isNull(i: Int): Boolean
}

interface Stmt : AutoCloseable {
    /** Supported arg types: String, Int, Long, Double, ByteArray (a BLOB), null. */
    fun exec(vararg args: Any?)
}

fun Row.intOrNull(i: Int): Int? = if (isNull(i)) null else int(i)
