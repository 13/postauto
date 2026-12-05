package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import okio.Buffer
import okio.buffer
import okio.source
import kotlinx.datetime.LocalDateTime
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * Imports the real STA feed. Skipped unless run with -Dgtfs.zip=/path/to/sta-time-tables.zip
 * Expected values were cross-checked with the official EFA API / sta.py.
 */
class GtfsIntegrationTest {
    @Test fun realFeed() {
        val path = System.getProperty("gtfs.zip").orEmpty()
        assumeTrue(path.isNotBlank() && File(path).exists(), "no gtfs.zip given")
        val db = File.createTempFile("sta", ".sqlite").apply { deleteOnExit() }
        val sql = openSql(db.path)
        val t0 = System.nanoTime()
        // Peak heap while importing (sampled), and when reading stop_times and shapes starts and ends.
        val rt = Runtime.getRuntime()
        System.gc()
        val base = rt.totalMemory() - rt.freeMemory()
        val peakHeap = java.util.concurrent.atomic.AtomicLong()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = Thread {
            while (running.get()) {
                peakHeap.accumulateAndGet(rt.totalMemory() - rt.freeMemory(), ::maxOf)
                Thread.sleep(5)
            }
        }.apply { isDaemon = true; start() }
        var readFrom = 0L
        var readTo = 0L
        // stop_times and shapes are read at the same time (progress 0.08 to 0.85), then the rest is written and indexed.
        kotlinx.coroutines.runBlocking {
            GtfsImporter(sql) { p ->
                if (p >= 0.08f && readFrom == 0L) readFrom = System.nanoTime()
                if (p >= 0.85f && readTo == 0L) readTo = System.nanoTime()
            }.import(ZipArchive.open(FileSystem.SYSTEM, path.toPath()), "test", "now")
        }
        running.set(false)
        sampler.join()
        val peak = peakHeap.get()
        println("import: ${(System.nanoTime() - t0) / 1_000_000} ms (stop_times and shapes ${(readTo - readFrom) / 1_000_000} ms), db ${db.length() / 1_000_000} MB")
        println("heap: ${base / 1_000_000} MB before, peak ${peak / 1_000_000} MB (max ${rt.maxMemory() / 1_000_000} MB)")
        val shapeBytes = sql.query("SELECT count(*), sum(length(pts)) FROM shape") { it.long(0) to it.long(1) }.single()
        val withShape = sql.query("SELECT count(*) FROM trip WHERE shape IS NOT NULL") { it.long(0) }.single()
        val points = sql.query("SELECT pts FROM shape") { ShapeCodec.decodeE5(it.blob(0)!!).third.toLong() }.sum()
        println("shapes: ${shapeBytes.first} geometries, $points points, ${shapeBytes.second / 1000} kB; $withShape trips with one")
        assertTrue(shapeBytes.first in 1000..9469)
        OfflineTimetable(sql).use { tt ->
            assertTrue(tt.hasShapes)
            val names = StationIndex(StationIndex.readTsv(File("bundled/stations.tsv").source().buffer()))
            tt.displayName = { names[it]?.name }
            // Tuesday 1 Dec 2026, 11:00 at Dorf Tirol, Busbahnhof: line 221 every 30 min from 11:17
            val d = tt.departures("it:22021:2401", LocalDateTime(2026, 12, 1, 11, 0), 4)
            d.forEach { println("${it.planned} ${it.line} → ${it.destination}") }
            assertEquals("11:17", d[0].planned.toLocalTime().toString())
            assertEquals("221", d[0].line)
            assertEquals("Meran, Bahnhof Meran", d[0].destination)
            // Its way along the streets: every stop of the trip within a few metres of it.
            val ref = d[0].offlineRef!!
            val shape = assertNotNull(tt.tripShape(ref)).map { (la, lo) -> app.postauto.presentation.GeoPoint(la, lo) }
            val measure = app.postauto.presentation.PathMeasure(shape)
            val stops = tt.tripStations(ref)
            println("221 shape: ${shape.size} points, ${measure.length.toInt()} m, stops off by up to " +
                stops.maxOf { measure.project(app.postauto.presentation.GeoPoint(it.lat!!, it.lon!!)).off }.toInt() + " m")
            assertTrue(stops.all { measure.project(app.postauto.presentation.GeoPoint(it.lat!!, it.lon!!)).off < 60 })
            // Direct trip Dorf Tirol → Meran Bahnhof
            val c = tt.connections("it:22021:2401", "it:22021:210", LocalDateTime(2026, 12, 1, 11, 0), 3)
            c.forEach { println("${it.departure.planned} → ${it.arrival.planned} ${it.legs[0].line}") }
            assertEquals("11:17", c[0].departure.planned!!.toLocalTime().toString())
            assertTrue(c[0].arrival.planned!!.isAfter(c[0].departure.planned!!))
            // With a change: Dorf Tirol → Brixen Bahnhof. EFA (live) gave 17:17 → 18:56 with one change.
            var t1 = System.nanoTime()
            val j = tt.connections("it:22021:2401", "it:22021:998", LocalDateTime(2026, 12, 1, 17, 0), 6)
            println("journeys (first, incl. loading): ${(System.nanoTime() - t1) / 1_000_000} ms")
            j.forEach { c -> println("${c.departure.planned} → ${c.arrival.planned} " + c.legs.joinToString(" | ") { "${it.line ?: "walk"} ${it.from.name} → ${it.to.name}" }) }
            assertEquals("17:17", j[0].departure.planned!!.toLocalTime().toString())
            assertTrue(j[0].arrival.planned!! <= LocalDateTime(2026, 12, 1, 19, 0), j[0].arrival.planned.toString())
            assertTrue(j.all { it.transfers in 1..3 })
            t1 = System.nanoTime()
            val j2 = tt.connections("it:22021:468", "it:22021:2401", LocalDateTime(2026, 12, 1, 8, 0), 6)
            println("journeys (new window): ${(System.nanoTime() - t1) / 1_000_000} ms")
            t1 = System.nanoTime()
            tt.connections("it:22021:468", "it:22021:998", LocalDateTime(2026, 12, 1, 8, 30), 6)
            println("journeys (cached window): ${(System.nanoTime() - t1) / 1_000_000} ms")
            j2.forEach { c -> println("${c.departure.planned} → ${c.arrival.planned} " + c.legs.joinToString(" | ") { "${it.line ?: "walk"} ${it.from.name} → ${it.to.name}" }) }
            assertTrue(j2.isNotEmpty())
            // Late evening at Bozen Bahnhof crosses midnight
            val late = tt.departures("it:22021:468", LocalDateTime(2026, 12, 1, 23, 50), 8)
            late.forEach { println("${it.planned} ${it.line} → ${it.destination}") }
            assertTrue(late.any { it.planned.toLocalDate() == LocalDateTime(2026, 12, 2, 0, 0).toLocalDate() })
        }
    }
}
