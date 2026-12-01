package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DriverSqlTest {
    @Test fun roundTripsAllTypes() {
        openSql(":memory:").use { sql ->
            sql.execute("CREATE TABLE t(a INTEGER, b TEXT, c REAL, d INTEGER)")
            sql.transaction { sql.prepare("INSERT INTO t VALUES(?,?,?,?)").use { it.exec(7L, "x", 1.5, null) } }
            val r = sql.query("SELECT a, b, c, d FROM t WHERE b = ?", listOf("x")) { listOf(it.long(0), it.str(1), it.double(2), it.isNull(3)) }
            assertEquals(listOf(listOf(7L, "x", 1.5, true)), r)
        }
    }

    @Test fun rollsBackFailedTransaction() {
        openSql(":memory:").use { sql ->
            sql.execute("CREATE TABLE t(a INTEGER)")
            runCatching { sql.transaction { sql.execute("INSERT INTO t VALUES(1)"); error("boom") } }
            assertEquals(0, sql.query("SELECT count(*) FROM t") { it.int(0) }.single())
        }
    }

    @Test fun manyThreadsShareOneConnection() {
        val f = File.createTempFile("driversql", ".db").apply { deleteOnExit() }
        openSql(f.path).use { sql ->
            sql.execute("CREATE TABLE t(a INTEGER)")
            sql.transaction { sql.prepare("INSERT INTO t VALUES(?)").use { s -> repeat(100) { s.exec(it) } } }
            val pool = Executors.newFixedThreadPool(4)
            val results = (1..4).map { pool.submit<Int> { (1..200).sumOf { sql.query("SELECT count(*) FROM t") { r -> r.int(0) }.single() } } }
            pool.shutdown()
            pool.awaitTermination(30, TimeUnit.SECONDS)
            results.forEach { assertEquals(200 * 100, it.get()) }
        }
    }
}
