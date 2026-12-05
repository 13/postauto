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
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.request.HttpResponseData
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import org.junit.jupiter.api.AfterEach
import okio.FileSystem
import okio.ForwardingFileSystem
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
    /** The size check (HEAD) fails, as it may on a flaky network: a scheduled update then downloads the feed. */
    private var headFails = false
    private val http = HttpClient(MockEngine { req ->
        requests += req.method
        if (headFails && req.method == HttpMethod.Head) return@MockEngine respond(ByteArray(0), HttpStatusCode.InternalServerError)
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

    /** Imported [importedDaysAgo] days ago (never checked since), ending [endsInDays] days from today. */
    private suspend fun storeEnding(endsInDays: Int, importedDaysAgo: Int): TimetableStore {
        store().update(force = true)
        settings.remove("checked_at")
        val today = nowLocal().date
        meta(
            "valid_to" to ymd(today.plus(endsInDays, kotlinx.datetime.DateTimeUnit.DAY)),
            "imported_at" to kotlinx.datetime.LocalDateTime(today.minus(importedDaysAgo, kotlinx.datetime.DateTimeUnit.DAY), kotlinx.datetime.LocalTime(0, 0)).toString(),
        )
        return store().also { it.open() }
    }

    /**
     * The provider dropped the next timetable year from the feed a week before the December change (2026): while the
     * timetable ends soon the server is asked daily, so a feed republished meanwhile arrives in time.
     */
    @Test fun endingTimetableIsCheckedDaily() = runBlocking {
        assertTrue(storeEnding(endsInDays = 7, importedDaysAgo = 2).isStale(), "ends in a week, checked 2 days ago")
        assertFalse(storeEnding(endsInDays = 30, importedDaysAgo = 2).isStale(), "ends in a month: weekly is enough")
        assertTrue(storeEnding(endsInDays = 30, importedDaysAgo = 7).isStale(), "a week old")
    }

    @Test fun endingTimetableCheckedTodayIsNotStale() = runBlocking {
        val s = storeEnding(endsInDays = 3, importedDaysAgo = 5)
        settings.putString("checked_at", nowLocal().toString())
        assertFalse(s.isStale(), "the server was asked today")
        requests.clear()
        s.update(force = false)
        assertEquals(emptyList<HttpMethod>(), requests)
    }

    @Test fun endsSoonCountsDaysToTheLastDay() {
        val today = kotlinx.datetime.LocalDate(2026, 12, 2)
        assertTrue(TimetableStore.endsSoon(kotlinx.datetime.LocalDate(2026, 12, 12), today), "10 days")
        assertFalse(TimetableStore.endsSoon(kotlinx.datetime.LocalDate(2026, 12, 13), today), "11 days")
        assertTrue(TimetableStore.endsSoon(kotlinx.datetime.LocalDate(2026, 11, 30), today), "already ended")
        assertFalse(TimetableStore.endsSoon(null, today), "unknown")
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

    /** The shared client's 20 s request deadline must not cut the (much longer) timetable download. */
    @Test fun downloadLongerThanTheRequestDeadlineCompletes() = runBlocking {
        val body = feed
        val slow = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Head) return@MockEngine respond(ByteArray(0), HttpStatusCode.OK)
            val channel = ByteChannel()
            kotlinx.coroutines.GlobalScope.launch {
                val step = body.size / 10 + 1
                body.asList().chunked(step).forEach { chunk ->
                    channel.writeFully(chunk.toByteArray()); channel.flush()
                    delay(100) // well below the stall guard, ~1 s in total
                }
                channel.close()
            }
            respond(channel, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, body.size.toString()))
        }) {
            install(HttpTimeout) { requestTimeoutMillis = 300 } // as in sharedHttpClient, but short
        }
        val store = TimetableStore(dir.path.toPath() / "data", dir.path.toPath() / "cache", settings, http = slow, stallTimeout = 2.seconds)
        withTimeout(10.seconds) { store.update(force = true) }
        assertTrue(store.status.value is TimetableStore.Status.Ready)
        Unit
    }

    /** A widget or screen querying while an update swaps the database must never see a closed connection. */
    @Test fun queriesDuringUpdatesNeverFail() = runBlocking {
        val s = store()
        s.update(force = true)
        val midnight = kotlinx.datetime.LocalDateTime(nowLocal().date, kotlinx.datetime.LocalTime(0, 0))
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        var queries = 0
        val nullsAfterFirst = java.util.concurrent.atomic.AtomicInteger()
        val reader = Thread {
            while (!stop.get()) {
                try {
                    if (s.read { tt -> tt.departures("it:1:10", midnight, 1) } == null) nullsAfterFirst.incrementAndGet()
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
        assertEquals(0, nullsAfterFirst.get(), "a query saw no timetable during a swap")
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

    /** Simulates a database from before shapes were kept (no shape table, no meta "shapes"). */
    @Test fun oldTimetableWithoutShapesStaysInUseAndIsReimported() = runBlocking {
        store().update(force = true)
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use {
            it.execute("DELETE FROM meta WHERE key='shapes'")
            it.execute("DROP TABLE shape")
        }
        val s = store().also { it.open() }
        assertTrue(s.needsShapes)
        assertTrue(s.isStale(), "re-imported at the next update")
        assertEquals(listOf("221"), s.lines()?.take(1), "still in use meanwhile")
        requests.clear()
        s.update(force = false)
        assertTrue(HttpMethod.Get in requests, "downloads although the feed size is unchanged")
        assertFalse(s.needsShapes)
    }

    /** Simulates a database from before wheelchair and bike info was kept (no trip.access column). */
    private suspend fun storeWithoutAccess(importedLongAgo: Boolean = false): TimetableStore {
        store().update(force = true)
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use {
            it.execute("ALTER TABLE trip DROP COLUMN access")
            if (importedLongAgo) it.execute("UPDATE meta SET value = '2000-01-01T00:00' WHERE key = 'imported_at'")
        }
        return store().also { it.open() }
    }

    @Test fun oldTimetableWithoutAccessStaysInUse() = runBlocking {
        val s = storeWithoutAccess()
        assertTrue(s.needsTripAccess)
        assertFalse(s.isStale(), "no extra download: the next scheduled update fills it in")
        assertEquals(listOf("221"), s.lines()?.take(1))
    }

    @Test fun sizeShortcutSkippedWithoutAccess() = runBlocking {
        val s = storeWithoutAccess(importedLongAgo = true)
        assertTrue(s.isStale())
        requests.clear()
        s.update(force = false)
        assertTrue(HttpMethod.Get in requests, "downloads although the feed size is unchanged")
        assertFalse(s.needsTripAccess)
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

    @Test fun duplicateTripIdRejected() = runBlocking {
        val files = baseFiles().toMutableMap()
        files["trips.txt"] = files["trips.txt"]!! + "\nr,D,t1,Merano"
        val (_, e) = rejected(files)
        assertTrue(e.message!!.contains("duplicate trip_id"))
    }

    @Test fun duplicateRouteIdRejected() = runBlocking {
        val files = baseFiles().toMutableMap()
        files["routes.txt"] = files["routes.txt"]!! + "\nr,221,3"
        val (_, e) = rejected(files)
        assertTrue(e.message!!.contains("duplicate route_id"))
    }

    @Test fun timelessStopTimesRejected() = runBlocking {
        val files = baseFiles().toMutableMap()
        files["stop_times.txt"] = files["stop_times.txt"]!!.replaceFirst("arrival_time,departure_time", "arr,dep")
        val (_, e) = rejected(files)
        assertTrue(e.message!!.contains("arrival_time"))
    }

    @Test fun blankIntFieldRejected() = runBlocking {
        store().update(force = true)
        meta("imported_at" to "2020-01-01T00:00:00")
        val s = store().also { it.open() }
        val files = baseFiles().toMutableMap()
        val cal = files["calendar.txt"]!!.lines()
        files["calendar.txt"] = cal[0] + "\n" + cal[1].split(",").toMutableList().also { it[8] = "" }.joinToString(",")
        feed = feed(files)
        assertThrows<FeedRejected> { s.update(force = true) }
        requests.clear()
        s.update(force = false)
        assertEquals(listOf(HttpMethod.Head), requests, "only the size check, no second download")
        Unit
    }

    @Test fun crlfAndBomFeedImports() = runBlocking {
        val plain = store().also { it.update(force = true) }.lines()
        feed = feed(baseFiles().mapValues { (_, v) -> "\uFEFF" + v.replace("\n", "\r\n") })
        val s = store()
        s.update(force = true)
        assertEquals(plain, s.lines())
    }

    private fun meta(vararg kv: Pair<String, String>) =
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use { db ->
            kv.forEach { (k, v) -> db.execute("INSERT OR REPLACE INTO meta VALUES('$k','$v')") }
        }

    /** Imports the good feed, pretends it had [rows] stop times (and [extra] meta), reopens, then switches to a 2-row feed. */
    private suspend fun storeWithBigHistory(vararg extra: Pair<String, String>): TimetableStore {
        store().update(force = true)
        meta("st_rows" to "1000", *extra)
        return store().also { it.open() }
    }

    @Test fun shrunkFeedRejected() = runBlocking {
        val s = storeWithBigHistory()
        val e = assertThrows<FeedRejected> { s.update(force = true) }
        assertEquals(listOf("221"), s.lines())
        assertTrue(s.lastError.value!!.contains("shrank"), s.lastError.value)
        assertEquals(e.message, s.lastError.value)
    }

    /**
     * "Will be retried" describes the stopped download, not the next one: it goes as soon as the next update starts, so
     * a retry that then fails shows its own error rather than a stale "interrupted".
     */
    @Test fun interruptedFlagIsClearedWhenTheNextUpdateStartsEvenIfItFails() = runBlocking {
        val s = store()
        s.update(force = true)
        assertEquals(false, s.interrupted.value)
        s.markInterrupted()
        assertEquals(true, s.interrupted.value)
        feed = feed(baseFiles() - "stops.txt")
        assertThrows<FeedRejected> { s.update(force = true) }
        assertEquals(false, s.interrupted.value)
        assertNotNull(s.lastError.value)
    }

    @Test fun shrunkFeedAcceptedWhenCurrentExpired() = runBlocking {
        val s = storeWithBigHistory("valid_to" to "20200101")
        s.update(force = true)
        assertEquals(listOf("221"), s.lines())
        assertEquals(null, s.lastError.value)
    }

    @Test fun shrunkFeedAcceptedOnThirdAttempt() = runBlocking {
        val s = storeWithBigHistory()
        repeat(2) { assertThrows<FeedRejected> { s.update(force = true) } }
        s.update(force = true)
        assertEquals(null, s.lastError.value)
        // Success resets the lockout: a later shrink is rejected again.
        meta("st_rows" to "1000")
        val again = store().also { it.open() }
        assertThrows<FeedRejected> { again.update(force = true) }
        Unit
    }

    @Test fun rejectedFeedNotDownloadedAgainAutomatically() = runBlocking {
        store().update(force = true)
        meta("imported_at" to "2020-01-01T00:00:00") // stale, so scheduled updates reach the server
        val s = store().also { it.open() }
        feed = feed(baseFiles() - "stops.txt")
        assertThrows<FeedRejected> { s.update(force = true) }
        requests.clear()
        s.update(force = false)
        assertEquals(listOf(HttpMethod.Head), requests, "only the size check, no second download")
        assertThrows<FeedRejected> { s.update(force = true) } // a user update still tries
        Unit
    }

    /**
     * After a rejection the provider may keep serving the same file until the current timetable has expired: the
     * remembered rejected size must not then keep the scheduled update from replacing an expired timetable.
     */
    @Test fun rememberedRejectedSizeIgnoredOnceCurrentExpired() = runBlocking {
        store().update(force = true)
        meta("valid_to" to "20200101")
        settings.putLong("feed_size", feed.size + 1L) // the installed feed differed from what the server offers now
        settings.putLong("rejected_size", feed.size.toLong())
        settings.putLong("shrink_size", feed.size.toLong()) // rejected for shrinking: no shrink check once expired
        settings.putInt("shrink_rejects", 1)
        val s = store().also { it.open() }
        assertTrue(s.isStale(), "an expired timetable is stale however recently it was imported")
        requests.clear()
        s.update(force = false)
        assertEquals(1, requests.count { it == HttpMethod.Get }, "downloads the feed")
        assertEquals(listOf("221"), s.lines())
        val ready = s.status.value as TimetableStore.Status.Ready
        assertTrue(ready.validTo!! >= nowLocal().date, "the new timetable is installed")
        Unit
    }

    /**
     * A feed rejected for anything but shrinking (expired, missing file) fails the same way however old the current
     * timetable is: with both expired, a scheduled update must stay a size check, not a 70 MB download each time.
     */
    @Test fun expiredFeedRejectionStillSkippedWhenCurrentExpired() = runBlocking {
        store().update(force = true)
        meta("valid_to" to "20200101")
        settings.putLong("feed_size", feed.size + 1L)
        settings.putLong("rejected_size", feed.size.toLong()) // no shrink_size: an expired or structural rejection
        val s = store().also { it.open() }
        requests.clear()
        s.update(force = false)
        assertEquals(listOf(HttpMethod.Head), requests, "only the size check, no download")
    }

    /**
     * A size once rejected for shrinking, downloaded again by the expiry bypass and now rejected for another reason
     * (here: the feed itself expired), must lose the bypass: otherwise every scheduled update downloads it again.
     */
    @Test fun shrinkThenExpiredRejectionOfSameSizeStopsDownloading() = runBlocking {
        store().update(force = true)
        meta("valid_to" to "20200101")
        val yesterday = nowLocal().date.minus(1, kotlinx.datetime.DateTimeUnit.DAY)
        val files = baseFiles().toMutableMap()
        files["calendar.txt"] = "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
            "D,1,1,1,1,1,1,1,20200101,${ymd(yesterday)}"
        feed = feed(files)
        settings.putLong("feed_size", feed.size + 1L)
        settings.putLong("rejected_size", feed.size.toLong()) // size S, earlier rejected for shrinking
        settings.putLong("shrink_size", feed.size.toLong())
        settings.putInt("shrink_rejects", 1)
        val s = store().also { it.open() }
        requests.clear()
        val e = assertThrows<FeedRejected> { s.update(force = false) }
        assertTrue(e.message!!.contains("expired"), e.message)
        val second = runCatching { s.update(force = false) }
        assertEquals(listOf(HttpMethod.Head, HttpMethod.Get, HttpMethod.Head), requests, "one download, then skipped")
        assertTrue(second.isSuccess, "a skipped update does not fail: ${second.exceptionOrNull()}")
    }

    /** Turns the database into one from before shapes were kept (a format upgrade is due), then reopens the store. */
    private suspend fun withoutShapesMarker(): TimetableStore {
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use { it.execute("DELETE FROM meta WHERE key='shapes'") }
        return store().also { it.open() }
    }

    private fun TimetableStore.stRows() = read { it.meta["st_rows"] }

    /**
     * A format upgrade makes the timetable stale, but must not bypass the remembered rejected size: otherwise every
     * scheduled run downloads the rejected 155 MB feed again, and (before the fix) its shrink rejects counted until
     * the third one replaced the timetable without the user ever asking.
     */
    @Test fun formatUpgradeDoesNotRedownloadRejectedFeed() = runBlocking {
        storeWithBigHistory().also { s -> assertThrows<FeedRejected> { s.update(force = true) } }
        val s2 = withoutShapesMarker()
        assertTrue(s2.needsShapes)
        requests.clear()
        repeat(3) { runCatching { s2.update(force = false) } }
        assertEquals(0, requests.count { it == HttpMethod.Get }, "the rejected feed is not downloaded again: $requests")
        assertEquals(listOf("221"), s2.lines())
        assertEquals("1000", s2.stRows(), "old database kept")
        assertTrue(s2.lastError.value.let { it == null || it.contains("shrank") }, s2.lastError.value)
    }

    /**
     * Only the user's own retries count toward accepting a feed that shrank: a shrink reject found by a scheduled
     * update (here the first download of a format upgrade) neither replaces the timetable nor brings that closer.
     */
    @Test fun automaticUpdatesNeverCountShrinkRejects() = runBlocking {
        store().update(force = true)
        meta("st_rows" to "1000", "imported_at" to nowLocal().date.minus(7, kotlinx.datetime.DateTimeUnit.DAY).let {
            kotlinx.datetime.LocalDateTime(it, kotlinx.datetime.LocalTime(0, 0)).toString()
        })
        val s = withoutShapesMarker()
        assertTrue(s.isStale())
        repeat(3) { runCatching { s.update(force = false) } }
        assertEquals(listOf("221"), s.lines())
        assertEquals("1000", s.stRows(), "old database kept after three scheduled updates")
        assertTrue(s.needsShapes, "old database kept after three scheduled updates")
        // The user's first and second retries are still rejected; the third accepts.
        repeat(2) { assertThrows<FeedRejected> { s.update(force = true) } }
        assertEquals("1000", s.stRows())
        s.update(force = true)
        assertEquals(null, s.lastError.value)
        assertFalse(s.needsShapes)
    }

    /**
     * Shrink rejects counted before 0.5.6 may have come from scheduled runs, and a scheduled update still downloads
     * when the size check fails. Such an update must never accept the shrunk feed, whatever the remembered count:
     * only the user's own (forced) update may replace the timetable with a much smaller one.
     */
    @Test fun automaticUpdateNeverAcceptsShrinkEvenWithTwoRejectsCounted() = runBlocking {
        store().update(force = true)
        meta("st_rows" to "1000", "imported_at" to "2020-01-01T00:00:00") // stale: the scheduled update runs
        settings.putLong("shrink_size", feed.size.toLong())
        settings.putInt("shrink_rejects", 2)
        val s = store().also { it.open() }
        headFails = true
        requests.clear()
        assertThrows<FeedRejected> { s.update(force = false) }
        assertEquals(1, requests.count { it == HttpMethod.Get }, "the failed size check let it download: $requests")
        assertEquals("1000", s.stRows(), "old database kept")
        assertTrue(s.lastError.value!!.contains("shrank"), s.lastError.value)
        s.update(force = true)
        assertEquals(null, s.lastError.value)
        assertEquals(null, s.stRows().takeIf { it == "1000" }, "the user's update accepts the shrunk feed")
    }

    /** A format upgrade of a feed that is unchanged on the server downloads it once, not on every scheduled run. */
    @Test fun formatUpgradeDownloadsOnceWhenFeedUnchanged() = runBlocking {
        store().update(force = true)
        val s = withoutShapesMarker()
        requests.clear()
        s.update(force = false)
        assertEquals(1, requests.count { it == HttpMethod.Get })
        assertFalse(s.needsShapes)
    }

    /** A clock that was set wrong (or an import stamped in the future) must not keep the timetable fresh for a year. */
    @Test fun futureImportTimeIsStale() = runBlocking {
        store().update(force = true)
        val future = nowLocal().let {
            kotlinx.datetime.LocalDateTime(it.date.plus(400, kotlinx.datetime.DateTimeUnit.DAY), kotlinx.datetime.LocalTime(it.hour, it.minute, it.second))
        }
        meta("imported_at" to future.toString())
        val s = store().also { it.open() }
        assertEquals(future, (s.status.value as TimetableStore.Status.Ready).importedAt, "parsed as the importer writes it")
        assertTrue(s.isStale())
    }

    @Test fun expiredFeedRejected() = runBlocking {
        val yesterday = nowLocal().date.minus(1, kotlinx.datetime.DateTimeUnit.DAY)
        val files = baseFiles().toMutableMap()
        files["calendar.txt"] = "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
            "D,1,1,1,1,1,1,1,20200101,${ymd(yesterday)}"
        val (s, _) = rejected(files)
        assertTrue(s.lastError.value!!.contains("expired"), s.lastError.value)
    }

    /** A failed integrity check is almost always local (a torn tmp file): retried as an I/O error, never remembered. */
    @Test fun failedQuickCheckIsAnIoErrorNotARejection() = runBlocking {
        val s = store()
        s.update(force = true)
        openSql((dir.path.toPath() / "data" / TimetableStore.DB_NAME).toString()).use { real ->
            val torn = object : app.postauto.core.Sql by real {
                override fun <T> query(sql: String, args: List<String>, row: (app.postauto.core.Row) -> T): List<T> =
                    if (sql == "PRAGMA quick_check") real.query("SELECT 'page 3: btree corrupt'", args, row) else real.query(sql, args, row)
            }
            val e = assertThrows<Exception> { s.verifyImported(torn, null) }
            assertTrue(e is IOException && e !is FeedRejected, "expected a plain IOException, got $e")
            assertTrue(e.message!!.contains("corrupt"), e.message)
        }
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

    @Test fun onOpenedFailureKeepsDatabase() = runBlocking {
        val s = store()
        s.onOpened = { error("index") }
        s.update(force = true)
        assertTrue(File(dir, "data/timetable.db").exists())
        assertTrue(s.status.value is TimetableStore.Status.Ready)
        Unit
    }

    @Test fun garbageFileIsReplacedByMissing() = runBlocking {
        File(dir, "data").mkdirs()
        val db = File(dir, "data/timetable.db")
        db.writeBytes(ByteArray(4096) { 0x41 })
        val s = store()
        s.open()
        assertEquals(TimetableStore.Status.Missing, s.status.value)
        assertFalse(db.exists())
    }

    @Test fun orphanTmpRemovedOnOpen() = runBlocking {
        File(dir, "data").mkdirs()
        val tmp = File(dir, "data/timetable.tmp.db").also { it.writeText("x") }
        val jr = File(dir, "data/timetable.tmp.db-journal").also { it.writeText("x") }
        store().open()
        assertFalse(tmp.exists())
        assertFalse(jr.exists())
    }
    // --- Resuming a stopped download (Range / If-Range) ---

    private class Get(val range: String?, val ifRange: String?) {
        /** First byte asked for by `Range: bytes=<n>-`. */
        val from: Int get() = range!!.removePrefix("bytes=").removeSuffix("-").toInt()
    }

    private val gets = mutableListOf<Get>()
    private val openChannels = mutableListOf<ByteChannel>()

    @AfterEach fun closeChannels() = runBlocking { openChannels.forEach { it.close() } }

    /** A server whose GETs are answered by [serve] (given the 0-based GET index and request); HEADs get an empty 200. */
    private fun server(serve: suspend MockRequestHandleScope.(Int, Get) -> HttpResponseData) = HttpClient(MockEngine { req ->
        if (req.method == HttpMethod.Head) return@MockEngine respond(ByteArray(0), HttpStatusCode.OK)
        val get = Get(req.headers[HttpHeaders.Range], req.headers[HttpHeaders.IfRange])
        gets += get
        serve(gets.size - 1, get)
    })

    /**
     * 200 with the full length announced, but only the first [n] bytes sent; the body never ends. The bytes are in the
     * channel before the response is returned, so the client reads them without waiting (the stall guard cannot fire
     * first: it only bounds a read that suspends).
     */
    private suspend fun MockRequestHandleScope.firstBytesThenStall(body: ByteArray, n: Int, vararg validator: Pair<String, String>): HttpResponseData {
        val channel = ByteChannel().also { openChannels += it }
        channel.writeFully(body.copyOf(n)); channel.flush()
        return respond(channel, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength to listOf(body.size.toString()), *validator.map { it.first to listOf(it.second) }.toTypedArray()))
    }

    private fun MockRequestHandleScope.full(body: ByteArray, vararg validator: Pair<String, String>) =
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength to listOf(body.size.toString()), *validator.map { it.first to listOf(it.second) }.toTypedArray()))

    private fun MockRequestHandleScope.rest(body: ByteArray, from: Int, etag: String? = "\"v1\"") = respond(
        body.copyOfRange(from, body.size), HttpStatusCode.PartialContent,
        headersOf(
            *listOfNotNull(
                HttpHeaders.ContentLength to listOf((body.size - from).toString()),
                HttpHeaders.ContentRange to listOf("bytes $from-${body.size - 1}/${body.size}"),
                etag?.let { HttpHeaders.ETag to listOf(it) },
            ).toTypedArray(),
        ),
    )

    /** Every completed download, captured as it is renamed from `.part` (the zip itself is deleted after import). */
    private val downloaded = mutableListOf<ByteArray>()
    private val recordingFs = object : ForwardingFileSystem(FileSystem.SYSTEM) {
        override fun atomicMove(source: okio.Path, target: okio.Path) {
            if (source.name.endsWith(".part")) downloaded += read(source) { readByteArray() }
            super.atomicMove(source, target)
        }
    }

    private fun storeOn(client: HttpClient, stall: kotlin.time.Duration = 30.seconds) =
        TimetableStore(dir.path.toPath() / "data", dir.path.toPath() / "cache", settings, fs = recordingFs, http = client, stallTimeout = stall)

    private val part get() = File(dir, "cache/gtfs.zip.part")

    /** Runs an update that stalls; only this attempt has a short guard, so the next one cannot stall by accident. */
    private suspend fun stallOnce(client: HttpClient, expectKept: Int?) {
        val s = storeOn(client, stall = 1.seconds)
        withTimeout(10.seconds) { assertThrows<IOException> { s.update(force = true) } }
        if (expectKept != null) assertEquals(expectKept.toLong(), part.length(), "the bytes received before the stall are kept")
    }

    /** Starts an update, waits until the client has provably written [n] bytes to disk, then cancels it. */
    private suspend fun kotlinx.coroutines.CoroutineScope.cancelAfter(s: TimetableStore, n: Int) {
        val job = launch { s.update(force = true) }
        withTimeout(10.seconds) { while (part.length() < n) delay(10) }
        job.cancelAndJoin()
        assertEquals(n.toLong(), part.length(), "the stopped download's bytes are kept")
    }

    private fun assertImportedWhole(s: TimetableStore, body: ByteArray) {
        assertTrue(s.status.value is TimetableStore.Status.Ready)
        assertTrue(downloaded.last().contentEquals(body), "the downloaded file is exactly the feed: nothing appended or spliced")
        assertEquals(body.size.toLong(), settings.getLongOrNull("feed_size"))
        assertFalse(part.exists(), "partial download removed once complete")
        assertEquals(null, settings.getStringOrNull("part_validator"))
    }

    @Test fun cancelledDownloadResumesWithRange() = runBlocking {
        val body = feed
        val half = body.size / 2
        val s = storeOn(server { i, g -> if (i == 0) firstBytesThenStall(body, half, HttpHeaders.ETag to "\"v1\"") else rest(body, g.from) })
        cancelAfter(s, half)

        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("bytes=$half-", gets[1].range)
        assertEquals("\"v1\"", gets[1].ifRange)
        assertImportedWhole(s, body)
    }

    @Test fun rangeIgnoredRestartsCleanly() = runBlocking {
        val body = feed
        val half = body.size / 2
        val s = storeOn(server { i, _ -> if (i == 0) firstBytesThenStall(body, half, HttpHeaders.ETag to "\"v1\"") else full(body, HttpHeaders.ETag to "\"v1\"") })
        cancelAfter(s, half)

        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("bytes=$half-", gets[1].range)
        assertEquals(body.size, downloaded.single().size, "rewritten from 0, not appended to the partial")
        assertImportedWhole(s, body)
    }

    @Test fun stalledDownloadResumes() = runBlocking {
        val body = feed
        val half = body.size / 2
        val client = server { i, g -> if (i == 0) firstBytesThenStall(body, half, HttpHeaders.ETag to "\"v1\"") else rest(body, g.from) }
        stallOnce(client, expectKept = half)

        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("bytes=$half-", gets[1].range)
        assertImportedWhole(s, body)
    }

    @Test fun lastModifiedIsTheValidatorWithoutAnEtag() = runBlocking {
        val body = feed
        val half = body.size / 2
        val date = "Wed, 02 Dec 2026 10:00:00 GMT"
        val client = server { i, g -> if (i == 0) firstBytesThenStall(body, half, HttpHeaders.LastModified to date) else rest(body, g.from, etag = null) }
        stallOnce(client, expectKept = half)
        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("bytes=$half-", gets[1].range)
        assertEquals(date, gets[1].ifRange)
        assertImportedWhole(s, body)
    }

    /** RFC 9110: If-Range needs a strong validator; a weak ETag is skipped in favour of Last-Modified. */
    @Test fun weakEtagFallsBackToLastModified() = runBlocking {
        val body = feed
        val half = body.size / 2
        val date = "Wed, 02 Dec 2026 10:00:00 GMT"
        val client = server { i, g ->
            if (i == 0) firstBytesThenStall(body, half, HttpHeaders.ETag to "W/\"v1\"", HttpHeaders.LastModified to date)
            else rest(body, g.from, etag = "W/\"v1\"")
        }
        stallOnce(client, expectKept = half)
        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("bytes=$half-", gets[1].range)
        assertEquals(date, gets[1].ifRange)
        assertImportedWhole(s, body)
    }

    @Test fun weakEtagAloneMeansNoResume() = runBlocking {
        val body = feed
        val client = server { i, _ -> if (i == 0) firstBytesThenStall(body, body.size / 2, HttpHeaders.ETag to "W/\"v1\"") else full(body) }
        stallOnce(client, expectKept = null)
        assertFalse(part.exists())
        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals(null, gets[1].range)
        assertImportedWhole(s, body)
    }

    @Test fun noValidatorMeansNoResume() = runBlocking {
        val body = feed
        val client = server { i, _ -> if (i == 0) firstBytesThenStall(body, body.size / 2) else full(body) }
        stallOnce(client, expectKept = null)
        assertFalse(part.exists(), "nothing to check a resume against: the partial is useless")
        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals(null, gets[1].range)
        assertImportedWhole(s, body)
    }

    @Test fun changedValidatorRestartsFromZero() = runBlocking {
        val old = feed
        val new = feed(baseFiles() + ("agency.txt" to "agency_id,agency_name\na,SASA"))
        val client = server { i, _ ->
            if (i == 0) firstBytesThenStall(old, old.size / 2, HttpHeaders.ETag to "\"v1\"")
            // If-Range no longer matches: a conforming server sends the whole new feed.
            else full(new, HttpHeaders.ETag to "\"v2\"")
        }
        stallOnce(client, expectKept = old.size / 2)
        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("\"v1\"", gets[1].ifRange)
        assertImportedWhole(s, new)
    }

    @Test fun wrongContentRangeRestarts() = runBlocking {
        val body = feed
        val half = body.size / 2
        val client = server { i, g ->
            when (i) {
                0 -> firstBytesThenStall(body, half, HttpHeaders.ETag to "\"v1\"")
                1 -> rest(body, g.from - 10) // not where we asked to start
                else -> full(body, HttpHeaders.ETag to "\"v1\"")
            }
        }
        stallOnce(client, expectKept = half)
        val s = storeOn(client)
        withTimeout(10.seconds) { s.update(force = true) }
        assertEquals("bytes=$half-", gets[1].range)
        assertEquals(null, gets[2].range, "restarted from 0")
        assertEquals(3, gets.size)
        assertImportedWhole(s, body)
    }

    @Test fun truncatedDownloadFailsAndIsDiscarded() = runBlocking {
        val body = feed
        val s = storeOn(server { _, _ ->
            val channel = ByteChannel().apply { writeFully(body.copyOf(body.size / 2)); flush(); close() }
            respond(channel, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength to listOf(body.size.toString()), HttpHeaders.ETag to listOf("\"v1\"")))
        })
        withTimeout(10.seconds) { assertThrows<IOException> { s.update(force = true) } }
        assertFalse(part.exists())
        assertEquals(null, settings.getStringOrNull("part_validator"))
    }

    @Test fun httpErrorDiscardsThePartial() = runBlocking {
        val body = feed
        val client = server { i, _ -> if (i == 0) firstBytesThenStall(body, body.size / 2, HttpHeaders.ETag to "\"v1\"") else respond(ByteArray(0), HttpStatusCode.InternalServerError) }
        stallOnce(client, expectKept = body.size / 2)
        withTimeout(10.seconds) { assertThrows<IOException> { storeOn(client).update(force = true) } }
        assertFalse(part.exists())
        assertEquals(null, settings.getStringOrNull("part_validator"))
    }

    @Test fun unchangedFeedDropsALeftoverPartial() = runBlocking {
        store().update(force = true)
        meta("imported_at" to "2020-01-01T00:00:00") // stale, so the scheduled update asks the server
        part.writeBytes(ByteArray(10))
        settings.putString("part_validator", "\"v1\"")
        requests.clear()
        store().also { it.open() }.update(force = false)
        assertEquals(listOf(HttpMethod.Head), requests)
        assertFalse(part.exists())
        assertEquals(null, settings.getStringOrNull("part_validator"))
    }
}
