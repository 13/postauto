package app.postauto.data

import app.postauto.core.nowLocal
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

    /** One daily trip Tirolo → Merano, valid for a year from today. */
    private val feed: ByteArray = run {
        val from = nowLocal().date
        val ymd = { d: kotlinx.datetime.LocalDate -> "%04d%02d%02d".format(d.year, d.month.ordinal + 1, d.day) }
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:1:10:0:1,\"Tirolo, Autostazione\",46.69,11.17\nit:1:20:0:1,\"Merano, Stazione\",46.67,11.15",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${ymd(from)},${ymd(kotlinx.datetime.LocalDate(from.year + 1, from.month, 1))}",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\nr,D,t1,Merano",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt1,23:50:00,23:50:00,it:1:10:0:1,1\nt1,24:10:00,24:10:00,it:1:20:0:1,2",
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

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
}
