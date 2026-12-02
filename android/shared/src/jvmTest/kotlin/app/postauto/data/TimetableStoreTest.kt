package app.postauto.data

import app.postauto.core.FeedRejected
import app.postauto.core.nowLocal
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import app.postauto.core.openSql
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TimetableStoreTest {
    @TempDir lateinit var dir: File

    private val ymd = { d: kotlinx.datetime.LocalDate -> "%04d%02d%02d".format(d.year, d.month.ordinal + 1, d.day) }

    /** One daily trip Tirolo → Merano, valid for a year from today. */
    private fun baseFiles(): Map<String, String> {
        val from = nowLocal().date
        return mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:1:10:0:1,\"Tirolo, Autostazione\",46.69,11.17\nit:1:20:0:1,\"Merano, Stazione\",46.67,11.15",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${ymd(from)},${ymd(kotlinx.datetime.LocalDate(from.year + 1, from.month, 1))}",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\nr,D,t1,Merano",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt1,23:50:00,23:50:00,it:1:10:0:1,1\nt1,24:10:00,24:10:00,it:1:20:0:1,2",
        )
    }

    private fun feed(files: Map<String, String>): ByteArray = ByteArrayOutputStream().also { bo ->
        ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private var feed: ByteArray = feed(baseFiles())

    private val requests = mutableListOf<HttpMethod>()
    private val http = HttpClient(MockEngine { req ->
        requests += req.method
        respond(if (req.method == HttpMethod.Head) ByteArray(0) else feed, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, feed.size.toString()))
    })
    private val settings = MapSettings()

    private fun store() = TimetableStore(dir.path.toPath() / "data", dir.path.toPath() / "cache", settings, http = http)

    @Test fun downloadsImportsAndOpens() = runBlocking {
        val s = store()
        s.update(force = true)
        val ready = s.status.value as TimetableStore.Status.Ready
        assertTrue(ready.sizeBytes > 0)
        assertEquals(listOf("221"), s.read { tt -> tt.departures("it:1:10", nowLocal().date.let { kotlinx.datetime.LocalDateTime(it, kotlinx.datetime.LocalTime(0, 0)) }, 1).map { it.line } })
        assertFalse(File(dir, "cache/gtfs.zip").exists(), "download is deleted after import")
        assertEquals(listOf(HttpMethod.Get), requests)
    }

    @Test fun reopensExistingDatabase() = runBlocking {
        store().update(force = true)
        val again = store()
        again.open()
        assertTrue(again.hasTimetable)
    }

    @Test fun scheduledUpdateOfFreshTimetableDoesNothing() = runBlocking {
        val s = store()
        s.update(force = true)
        requests.clear()
        settings.remove("checked_at")
        // Make the timetable look old: only then does the scheduled update ask the server.
        val old = TimetableStore(dir.path.toPath() / "data", dir.path.toPath() / "cache", settings, http = http)
        old.open()
        assertFalse(old.isStale(), "fresh import is not stale")
        old.update(force = false)
        assertEquals(emptyList<HttpMethod>(), requests, "fresh timetable: no request at all")
    }

    /** The JVM (desktop) engine has no read timeout: a server that stops sending must not hang the update forever. */
    @Test fun stalledDownloadFailsInsteadOfHanging() = runBlocking {
        val stalling = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Head) return@MockEngine respond(ByteArray(0), HttpStatusCode.OK)
            val body = ByteChannel().apply { writeFully(ByteArray(100)); flush() } // never closed
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1000000"))
        })
        val store = TimetableStore(dir.path.toPath() / "data", dir.path.toPath() / "cache", settings, http = stalling, stallTimeout = 300.milliseconds)
        withTimeout(10.seconds) { assertThrows<IOException> { store.update(force = true) } }
        assertNotNull(store.lastError.value)
        assertEquals(null, store.progress.value)
    }

    /** A widget or screen querying while an update swaps the database must never see a closed connection. */
    @Test fun queriesDuringUpdatesNeverFail() = runBlocking {
        val s = store()
        s.update(force = true)
        val midnight = kotlinx.datetime.LocalDateTime(nowLocal().date, kotlinx.datetime.LocalTime(0, 0))
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        var queries = 0
        val reader = Thread {
            while (!stop.get()) {
                try {
                    s.read { tt -> tt.departures("it:1:10", midnight, 1) }
                    queries++
                } catch (t: Throwable) {
                    failures += t
                }
            }
        }.apply { start() }
        repeat(3) { s.update(force = true) }
        stop.set(true)
        reader.join()
        assertTrue(failures.isEmpty(), "query failed during update: ${failures.firstOrNull()}")
        assertTrue(queries > 0)
    }

    @Test fun isStaleWithoutTimetable() = assertTrue(store().isStale())

    /** Simulates a database from before ids were kept, then reopens the store on it. */
    private suspend fun storeWithoutIds(): TimetableStore {
        store().update(force = true)
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use { it.execute("DELETE FROM meta WHERE key='rt_ids'") }
        return store().also { it.open() }
    }

    @Test fun staleWithoutRealtimeIds() = runBlocking {
        val s = storeWithoutIds()
        assertTrue(s.needsRealtimeIds)
        assertTrue(s.isStale(), "just imported, but without ids")
    }

    @Test fun sizeShortcutSkippedWithoutIds() = runBlocking {
        val s = storeWithoutIds()
        requests.clear()
        s.update(force = false)
        assertTrue(HttpMethod.Get in requests, "downloads although the feed size is unchanged")
        assertFalse(s.needsRealtimeIds)
    }

    private val midnight get() = kotlinx.datetime.LocalDateTime(nowLocal().date, kotlinx.datetime.LocalTime(0, 0))
    private fun TimetableStore.lines() = read { tt -> tt.departures("it:1:10", midnight, 1).map { it.line } }

    /** Imports the good feed, then offers [bad] and expects it to be rejected with the old timetable intact. */
    private suspend fun rejected(bad: Map<String, String>): Pair<TimetableStore, FeedRejected> {
        val s = store()
        s.update(force = true)
        feed = feed(bad)
        val e = assertThrows<FeedRejected> { s.update(force = true) }
        assertEquals(listOf("221"), s.lines(), "old timetable is kept")
        assertEquals(e.message, s.lastError.value)
        return s to e
    }

    @Test fun missingStopsKeepsOldTimetable() = runBlocking {
        val (s, _) = rejected(baseFiles() - "stops.txt")
        assertTrue(s.lastError.value!!.contains("stops.txt"))
    }

    @Test fun renamedColumnRejected() = runBlocking {
        val files = baseFiles().toMutableMap()
        files["stop_times.txt"] = files["stop_times.txt"]!!.replaceFirst("stop_id", "stopid")
        val (_, e) = rejected(files)
        assertTrue(e.message!!.contains("stop_times.txt") && e.message!!.contains("stop_id"))
    }

    @Test fun shrunkFeedRejected() = runBlocking {
        store().update(force = true)
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use { it.execute("INSERT OR REPLACE INTO meta VALUES('st_rows','1000')") }
        val s = store().also { it.open() }
        assertThrows<FeedRejected> { s.update(force = true) }
        assertEquals(listOf("221"), s.lines())
    }

    @Test fun expiredFeedRejected() = runBlocking {
        val yesterday = nowLocal().date.minus(1, kotlinx.datetime.DateTimeUnit.DAY)
        val files = baseFiles().toMutableMap()
        files["calendar.txt"] = "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
            "D,1,1,1,1,1,1,1,20200101,${ymd(yesterday)}"
        rejected(files)
        Unit
    }

    @Test fun calendarDatesOnlyFeedAccepted() = runBlocking {
        val files = baseFiles().toMutableMap()
        files.remove("calendar.txt")
        files["calendar_dates.txt"] = "service_id,date,exception_type\nD,${ymd(nowLocal().date)},1\nD,${ymd(nowLocal().date.plus(30, kotlinx.datetime.DateTimeUnit.DAY))},1"
        feed = feed(files)
        val s = store()
        s.update(force = true)
        assertEquals(listOf("221"), s.lines())
    }
}
