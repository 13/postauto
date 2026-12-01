package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDateTime
import java.util.zip.ZipFile

/**
 * Imports the real STA feed. Skipped unless run with -Dgtfs.zip=/path/to/sta-time-tables.zip
 * Expected values were cross-checked with the official EFA API / sta.py.
 */
class GtfsIntegrationTest {
    @Test fun realFeed() {
        val path = System.getProperty("gtfs.zip").orEmpty()
        assumeTrue(path.isNotBlank() && File(path).exists(), "no gtfs.zip given")
        val db = File.createTempFile("sta", ".sqlite").apply { deleteOnExit() }
        val sql = JdbcSql(db.path)
        val t0 = System.nanoTime()
        ZipFile(path).use { GtfsImporter(sql).import(it, "test", "now") }
        println("import: ${(System.nanoTime() - t0) / 1_000_000} ms, db ${db.length() / 1_000_000} MB")
        OfflineTimetable(sql).use { tt ->
            val names = StationIndex(StationIndex.readTsv(File("src/main/assets/stations.tsv").inputStream()))
            tt.displayName = { names[it]?.name }
            // Tuesday 1 Dec 2026, 11:00 at Dorf Tirol, Busbahnhof: line 221 every 30 min from 11:17
            val d = tt.departures("it:22021:2401", LocalDateTime.of(2026, 12, 1, 11, 0), 4)
            d.forEach { println("${it.planned} ${it.line} → ${it.destination}") }
            assertEquals("11:17", d[0].planned.toLocalTime().toString())
            assertEquals("221", d[0].line)
            assertEquals("Meran, Bahnhof Meran", d[0].destination)
            // Direct trip Dorf Tirol → Meran Bahnhof
            val c = tt.connections("it:22021:2401", "it:22021:210", LocalDateTime.of(2026, 12, 1, 11, 0), 3)
            c.forEach { println("${it.departure.planned} → ${it.arrival.planned} ${it.legs[0].line}") }
            assertEquals("11:17", c[0].departure.planned!!.toLocalTime().toString())
            assertTrue(c[0].arrival.planned!!.isAfter(c[0].departure.planned))
            // Late evening at Bozen Bahnhof crosses midnight
            val late = tt.departures("it:22021:468", LocalDateTime.of(2026, 12, 1, 23, 50), 8)
            late.forEach { println("${it.planned} ${it.line} → ${it.destination}") }
            assertTrue(late.any { it.planned.toLocalDate() == LocalDateTime.of(2026, 12, 2, 0, 0).toLocalDate() })
        }
    }
}
