package app.postauto.data

import app.postauto.core.Leg
import app.postauto.core.LineRoutes
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.Departure
import app.postauto.core.EfaParser
import app.postauto.core.Notice
import app.postauto.core.RealtimeClient
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.ZONE
import app.postauto.core.basicIso
import app.postauto.core.minusDays
import app.postauto.core.minusMinutes
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import okio.Buffer
import okio.BufferedSource
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Repository wiring of the GTFS-RT feeds: stored alerts, bus position and backup delays. */
class RealtimeRepositoryTest {
    @TempDir lateinit var dir: File

    private class TestPlatform(root: Path) : Platform {
        private val stores = mutableMapOf<String, Settings>()
        var online = true
        override val dataDir = root / "data"
        override val cacheDir = root / "cache"
        override fun settings(name: String) = stores.getOrPut(name) { MapSettings() }
        var lang = "de"
        override fun language() = lang
        override fun isOnline() = online
        /** Set to make the name list fail to read, as a rebuild of the index would on a damaged file. */
        var bundledFails = false
        val bundledOpened = AtomicInteger()
        override fun bundledStations(): BufferedSource {
            bundledOpened.incrementAndGet()
            if (bundledFails) throw IllegalStateException("names unreadable")
            return Buffer()
        }
    }

    private val today = nowLocal().date
    private val ymd = today.basicIso()

    /** Leaves G 5–6 minutes before now (whole minutes), daily: trip t3 (route r3, line 400) G → H 30 min later. */
    private val lateStart: LocalDateTime = run {
        val n = nowLocal().minusMinutes(5)
        LocalDateTime(n.date, kotlinx.datetime.LocalTime(n.hour, n.minute))
    }
    private val lateMinute = lateStart.hour * 60 + lateStart.minute

    private fun gtfsTime(minutes: Int) = "${(minutes / 60).toString().padStart(2, '0')}:${(minutes % 60).toString().padStart(2, '0')}:00"

    /**
     * Trip t1 (route r, line 221) runs daily A 10:00 → B 10:10 → C 10:20 → D 10:30; route r2 serves E → F;
     * route r3 serves G → H (see [lateStart]); route r4 (line 500) runs I → J at 09:00 (t4a) and 10:00 (t4b).
     * Never running (service N), only for the line's routes: r5, line 221 too, D → A (t5) and the loop A → B → A
     * (t7, headsign "Rundfahrt"); r6, another town's line 221, E → F (t6).
     */
    private val gtfs: ByteArray = run {
        val ymdOf = { d: LocalDate -> d.basicIso() }
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\n" +
                "it:1:1:0:1,A,46.1,11.1\nit:1:2:0:1,B,46.2,11.2\nit:1:3:0:1,C,46.3,11.3\nit:1:4:0:1,D,46.4,11.4\n" +
                "it:1:5:0:1,E,46.5,11.5\nit:1:6:0:1,F,46.6,11.6\nit:1:7:0:1,G,46.7,11.7\nit:1:8:0:1,H,46.8,11.8" +
                "\nit:1:9:0:1,I,46.9,11.9\nit:1:10:0:1,J,47.0,12.0",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3\nr2,300,3\nr3,400,3\nr4,500,3\nr5,221,3\nr6,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${ymdOf(today.minusDays(1))},${ymdOf(LocalDate(today.year + 1, today.month, 1))}\n" +
                "N,0,0,0,0,0,0,0,${ymdOf(today.minusDays(1))},${ymdOf(LocalDate(today.year + 1, today.month, 1))}",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign,wheelchair_accessible,bikes_allowed\nr,D,t1,D,1,1\nr2,D,t2,F,2,\nr3,D,t3,H,,\nr4,D,t4a,J,,\nr4,D,t4b,J,," +
                "\nr5,N,t5,A,,\nr5,N,t7,Rundfahrt,,\nr6,N,t6,F,,",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" +
                "t1,10:00:00,10:00:00,it:1:1:0:1,1\nt1,10:10:00,10:10:00,it:1:2:0:1,2\n" +
                "t1,10:20:00,10:20:00,it:1:3:0:1,3\nt1,10:30:00,10:30:00,it:1:4:0:1,4\n" +
                "t2,11:00:00,11:00:00,it:1:5:0:1,1\nt2,11:30:00,11:30:00,it:1:6:0:1,2\n" +
                "t3,${gtfsTime(lateMinute)},${gtfsTime(lateMinute)},it:1:7:0:1,1\n" +
                "t3,${gtfsTime(lateMinute + 30)},${gtfsTime(lateMinute + 30)},it:1:8:0:1,2\n" +
                "t4a,09:00:00,09:00:00,it:1:9:0:1,1\nt4a,09:30:00,09:30:00,it:1:10:0:1,2\n" +
                "t4b,10:00:00,10:00:00,it:1:9:0:1,1\nt4b,10:30:00,10:30:00,it:1:10:0:1,2\n" +
                "t5,12:00:00,12:00:00,it:1:4:0:1,1\nt5,12:30:00,12:30:00,it:1:1:0:1,2\n" +
                "t7,13:00:00,13:00:00,it:1:1:0:1,1\nt7,13:10:00,13:10:00,it:1:2:0:1,2\nt7,13:20:00,13:20:00,it:1:1:0:1,3\n" +
                "t6,12:00:00,12:00:00,it:1:5:0:1,1\nt6,12:30:00,12:30:00,it:1:6:0:1,2",
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

    /** Body per realtime feed / EFA endpoint; null = HTTP 500. */
    private val bodies = mutableMapOf<String, String?>()
    private val requests = mutableMapOf<String, AtomicInteger>()
    private val lastParams = mutableMapOf<String, Map<String, String>>()

    private fun MockRequestHandleScope.answer(req: HttpRequestData): HttpResponseData {
        val path = req.url.encodedPath
        val key = listOf("service-alerts", "trip-updates", "vehicle-positions", "XML_DM_REQUEST", "XML_TRIP_REQUEST2", "XML_STOPSEQCOORD_REQUEST")
            .firstOrNull { path.endsWith(it) }
            ?: return (nightGtfs ?: gtfs).let { respond(it, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, it.size.toString())) }
        requests.getOrPut(key) { AtomicInteger() }.incrementAndGet()
        lastParams[key] = req.url.parameters.entries().associate { (k, v) -> k to v.first() }
        val body = bodies[key] ?: return respond("boom", HttpStatusCode.InternalServerError)
        return respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    /** When set, served instead of [gtfs] by the next timetable download. */
    private var nightGtfs: ByteArray? = null

    private val http = HttpClient(MockEngine { answer(it) })
    private lateinit var platform: TestPlatform
    private lateinit var repo: Repository
    private lateinit var graph: AppGraph

    @Test fun searchSurvivesIndexRebuildFailure() = runBlocking {
        val before = repo.search("E")
        assertTrue(before.isNotEmpty())
        platform.bundledFails = true
        platform.lang = "it" // the stop-name language changed: the next call wants a rebuild, which fails
        assertEquals(before, repo.search("E"))
        repo.refreshNames() // must not throw either
        assertEquals(before, repo.search("E"))
    }

    @Test fun failedRebuildIsNotRetriedOnEveryCall() = runBlocking {
        val clock = kotlin.time.TestTimeSource()
        val again = Repository(
            platform, TimetableStore(platform.dataDir, platform.cacheDir, platform.settings("timetable_store"), http = http), http,
            rebuildClock = clock,
        )
        again.init()
        val before = again.search("E")
        assertTrue(before.isNotEmpty())
        platform.bundledFails = true
        platform.lang = "it"
        val opened = platform.bundledOpened.get()
        repeat(5) { assertEquals(before, again.search("E")) }
        assertEquals(opened + 1, platform.bundledOpened.get())
        clock += 59.seconds
        again.refreshNames()
        assertEquals(opened + 1, platform.bundledOpened.get())
        clock += 2.seconds
        assertEquals(before, again.search("E"))
        assertEquals(opened + 2, platform.bundledOpened.get())
    }

    @Test fun stationDoesNotWaitForStoreLock() {
        platform.lang = "it"
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread { repo.store.read { held.countDown(); release.await() } }.also { it.start() }
        try {
            assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // A blocking call cannot be cancelled by withTimeout, so run it aside and bound the wait.
            val lookup = java.util.concurrent.CompletableFuture.supplyAsync { repo.station("it:1:1") }
            try {
                lookup.get(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                fail("station() waited for the store lock")
            }
        } finally {
            release.countDown()
            holder.join()
        }
    }

    @BeforeEach fun setUp() {
        platform = TestPlatform(dir.path.toPath())
        graph = AppGraph(platform, ReminderAlarms.None, http = http)
        repo = graph.repository
        runBlocking {
            repo.init()
            graph.store.update(force = true)
        }
        assertTrue(graph.store.read { it.hasRealtimeIds } == true)
    }

    private val at = LocalDateTime(today, kotlinx.datetime.LocalTime(9, 0))

    private fun epoch(t: LocalDateTime) = t.toInstant(ZONE).epochSeconds

    private fun alertJson(id: String, entity: String, title: String, end: Long? = null) = """
        {"id":"$id","alert":{
          ${if (end != null) "\"active_period\":[{\"start\":1,\"end\":$end}]," else ""}
          "informed_entity":[$entity],"effect":"DETOUR",
          "header_text":{"translation":[{"text":"$title","language":"de"},{"text":"$title-it","language":"it"}]},
          "description_text":{"translation":[{"text":"$title text","language":"de"}]}}}
    """

    private fun alertsFeed(vararg entities: String) =
        """{"header":{"gtfs_realtime_version":"2.0","timestamp":${epoch(nowLocal())}},"entity":[${entities.joinToString(",")}]}"""

    private val stopAlertC = alertJson("stopC", """{"stop_id":"it:1:3:0:1"}""", "Haltestelle C verlegt")
    private val routeAlertR = alertJson("routeR", """{"route_id":"r"}""", "Umleitung 221")
    private val routeAlertR2 = alertJson("routeR2", """{"route_id":"r2"}""", "Umleitung 300")
    private val stopAlertE = alertJson("stopE", """{"stop_id":"it:1:5:0:1"}""", "Haltestelle E gesperrt")

    private fun tripUpdates(delay: Int, feedAt: Long) = """
        {"header":{"gtfs_realtime_version":"2.0","timestamp":$feedAt},"entity":[
          {"id":"u1","trip_update":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},
            "stop_time_update":[{"stop_sequence":2,"stop_id":"it:1:2:0:1","departure":{"delay":$delay}}]}}]}
    """

    @Test fun disruptionCheckMatchesFavouritesOnce() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertC, routeAlertR, routeAlertR2, stopAlertE)
        val prefs = graph.prefs
        prefs.toggleFavorite(Station("it:1:1", "A"), Station("it:1:3", "C"), lines = setOf("221|D"))
        assertEquals(emptyList(), graph.disruptions.check(), "setting off")
        assertEquals(null, requests["service-alerts"]?.get(), "nothing fetched while off")
        prefs.setDisruptionAlerts(true)
        // Destination station C, and route r via its line 221 from the timetable; not E, not line 300.
        assertEquals(listOf("stopC", "routeR"), graph.disruptions.check().map { it.alert.id })
        assertEquals(1, requests["service-alerts"]!!.get())
        assertEquals(setOf("stopC", "routeR"), prefs.notifiedAlerts.keys)
        assertEquals(emptyList(), graph.disruptions.check(), "each alert once")
        // A favourite added later gets the alerts already active at its stop.
        prefs.toggleFavorite(Station("it:1:5", "E"), null)
        assertEquals(listOf("stopE"), graph.disruptions.check().map { it.alert.id })
    }

    @Test fun stopPositionsFilledFromTimetable() = runBlocking {
        val efa = StopTime("it:1:2", "B", null, null, at, null, lat = 46.25, lon = 11.25)
        val address = StopTime(null, "Home", null, null, at, null)
        val leg = Leg("221", Mode.BUS, "D", StopTime("it:1:1", "A", null, null, at, null), StopTime("it:1:4", "D", at, null, null, null))
        val (filled, stops) = repo.withCoords(listOf(leg to listOf(efa, address, StopTime("it:1:3", "C", at, null, null, null)))).single()
        assertEquals(46.1 to 11.1, filled.from.lat to filled.from.lon)
        assertEquals(46.4 to 11.4, filled.to.lat to filled.to.lon)
        assertEquals(listOf(46.25 to 11.25, null to null, 46.3 to 11.3), stops.map { it.lat to it.lon }, "EFA's own position kept; unknown stays unknown")
    }

    @Test fun offlineBoardShowsStoredAlerts() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertC, routeAlertR, routeAlertR2, stopAlertE)
        repo.refreshAlerts()
        val b = repo.offlineDepartures("it:1:3", at)
        assertEquals("221", b.items.first().line)
        assertEquals(
            listOf(
                Notice("Haltestelle C verlegt", "Haltestelle C verlegt text", listOf("221")),
                Notice("Umleitung 221", "Umleitung 221 text", listOf("221")),
            ),
            b.notices.map { it.copy(alertIds = emptyList(), validity = null) },
        )
        // Stored alerts carry their own ids and active periods (open here: the feed gives none).
        assertTrue(b.notices.all { it.alertIds.size == 1 && it.validity != null })
        val c = repo.offlineConnections("it:1:3", "it:1:4", at)
        assertEquals(listOf("Haltestelle C verlegt", "Umleitung 221"), c.notices.map { it.title })
        assertEquals(listOf("221"), c.notices[0].lines)
    }

    /** A timetable whose only service ends 2026-12-12 and whose only trip leaves A at 24:05 (00:05 of the 13th). */
    private fun importNightFeed() = runBlocking {
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:1:1:0:1,A,46.1,11.1\nit:1:2:0:1,B,46.2,11.2",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,20261201,20261212",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\nr,D,t1,B" + (2..6).joinToString("") { "\nr,D,t$it,B" },
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" +
                "t1,24:05:00,24:05:00,it:1:1:0:1,1\nt1,24:20:00,24:20:00,it:1:2:0:1,2" +
                // Daytime trips only to keep the import above the shrink guard's half-size floor.
                (2..6).joinToString("") { "\nt$it,0$it:00:00,0$it:00:00,it:1:1:0:1,1\nt$it,0$it:10:00,0$it:10:00,it:1:2:0:1,2" },
        )
        nightGtfs = ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
        graph.store.update(force = true)
        assertEquals(LocalDate(2026, 12, 12), graph.store.read { it.validTo })
    }

    @Test fun offlineBoardAfterMidnightOfLastDay() = runBlocking {
        importNightFeed()
        val b = repo.offlineDepartures("it:1:1", LocalDateTime(2026, 12, 13, 0, 0))
        assertEquals(listOf(LocalDateTime(2026, 12, 13, 0, 5)), b.items.map { it.planned })
    }

    @Test fun offlineBoardLaterThatDayIsOutOfRange() = runBlocking {
        importNightFeed()
        try {
            repo.offlineDepartures("it:1:1", LocalDateTime(2026, 12, 13, 8, 0))
            fail("expected OutOfRange")
        } catch (e: NoDataException.OutOfRange) {
        }
    }

    /** One EFA departure monitor stop event of a bus [line] leaving at [planned]. */
    private fun dmEvent(line: String, planned: LocalDateTime) = """
        {"departureTimePlanned":"${planned.toInstant(ZONE)}","location":{"id":"it:1:1:0:1","type":"platform"},
         "transportation":{"number":"$line","product":{"class":5},"destination":{"name":"D"}}}
    """

    @Test fun liveDeparturesGetAccessFromTimetable() = runBlocking {
        val ten = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 0))
        bodies["XML_DM_REQUEST"] = """{"stopEvents":[${dmEvent("221", ten)},${dmEvent("999", ten)}]}"""
        val b = repo.liveDepartures("it:1:1", at)
        assertEquals(Source.LIVE, b.source)
        assertEquals(listOf("221", "999"), b.items.map { it.line })
        // Line 221 is matched to timetable trip t1; line 999 matches no trip and stays unknown (never another bus's).
        assertEquals(listOf(true to true, null to null), b.items.map { it.wheelchair to it.bikes })
    }

    /** [dmEvent] at stop C with today's strike notice (no date in it: the board's day), band 9:30–10:05. */
    private fun strikeEvent(line: String, planned: LocalDateTime, cancelled: Boolean = false) = """
        {"departureTimePlanned":"${planned.toInstant(ZONE)}","isCancelled":$cancelled,"location":{"id":"it:1:3:0:1","type":"platform"},
         "transportation":{"number":"$line","product":{"class":5},"destination":{"name":"D"}},
         "infos":[{"type":"lineInfo","infoLinks":[{"title":"Streik","content":"Streik.\n\nDer Mindestdienst zwischen 9:30 und 10:05 Uhr ist gewährleistet."}]}]}
    """

    @Test fun liveDeparturesGetStrikeStatusFromTripStart() = runBlocking {
        val tenTwenty = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 20))
        val tenOne = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 1))
        bodies["XML_DM_REQUEST"] = """{"stopEvents":[
            ${strikeEvent("221", tenTwenty)},${strikeEvent("999", tenTwenty)},${strikeEvent("999", tenOne)},
            ${strikeEvent("221", tenTwenty, cancelled = true)},${dmEvent("300", tenTwenty)}]}"""
        val b = repo.liveDepartures("it:1:3", at)
        assertEquals(
            listOf(
                // Trip t1 started at A at 10:00, inside the band, though it leaves C at 10:20.
                app.postauto.core.StrikeStatus.GUARANTEED,
                // No timetable trip: the departure here (10:20) stands in, outside the band.
                app.postauto.core.StrikeStatus.MAY_BE_CANCELLED,
                // … 10:01 is inside it.
                app.postauto.core.StrikeStatus.GUARANTEED,
                null, // cancelled
                null, // the notice is not attached to line 300
            ),
            b.items.sortedBy { it.planned }.let { s -> listOf(s[1], s[2], s[0], s[3], s[4]) }.map { it.strike },
        )
    }

    @Test fun liveConnectionLegsGetStrikeStatus() = runBlocking {
        val tenTwenty = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 20))
        val leg = """{"origin":{"id":"it:1:3:0:1","parent":{"id":"it:1:3"},"departureTimePlanned":"${tenTwenty.toInstant(ZONE)}"},
            "destination":{"id":"it:1:4:0:1","parent":{"id":"it:1:4"},"arrivalTimePlanned":"${tenTwenty.plusMinutes(10).toInstant(ZONE)}"},
            "transportation":{"number":"221","product":{"class":5},"destination":{"name":"D"}},
            "infos":[{"infoLinks":[{"title":"Sciopero","content":"Fasce di garanzia dalle ore 09:30 alle ore 10:05."}]}]}"""
        bodies["XML_TRIP_REQUEST2"] = """{"journeys":[{"legs":[$leg]}]}"""
        val b = repo.liveConnections("it:1:3", "it:1:4", at)
        assertEquals(listOf(app.postauto.core.StrikeStatus.GUARANTEED), b.items.single().legs.map { it.strike })
    }

    /** A connection's notice applies only when its dates say so, as on a departure board (no ⚠ the day after a strike). */
    @Test fun liveConnectionNoticesGetValidity() = runBlocking {
        val tenTwenty = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 20))
        val leg = """{"origin":{"id":"it:1:3:0:1","parent":{"id":"it:1:3"},"departureTimePlanned":"${tenTwenty.toInstant(ZONE)}"},
            "destination":{"id":"it:1:4:0:1","parent":{"id":"it:1:4"},"arrivalTimePlanned":"${tenTwenty.plusMinutes(10).toInstant(ZONE)}"},
            "transportation":{"number":"221","product":{"class":5},"destination":{"name":"D"}},
            "infos":[{"infoLinks":[{"title":"Sciopero","content":"Sciopero venerdì 4 dicembre 2026."}]}]}"""
        bodies["XML_TRIP_REQUEST2"] = """{"journeys":[{"legs":[$leg]}]}"""
        val b = repo.liveConnections("it:1:3", "it:1:4", at)
        val dec4 = kotlinx.datetime.LocalDate(2026, 12, 4)
        assertEquals(
            listOf(LocalDateTime(dec4, kotlinx.datetime.LocalTime(0, 0)) to LocalDateTime(kotlinx.datetime.LocalDate(2026, 12, 5), kotlinx.datetime.LocalTime(0, 0))),
            b.notices.single().validity,
        )
    }

    @Test fun noStrikeStatusWithoutStrikeNotice() = runBlocking {
        val ten = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 0))
        bodies["XML_DM_REQUEST"] = """{"stopEvents":[${dmEvent("221", ten)}]}"""
        assertEquals(listOf(null), repo.liveDepartures("it:1:1", at).items.map { it.strike })
    }

    @Test fun liveBoardKeepsEfaNoticesOnly() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertC, routeAlertR)
        repo.refreshAlerts()
        val efa = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText()
        bodies["XML_DM_REQUEST"] = efa
        val b = repo.liveDepartures("it:1:3", at)
        assertEquals(Source.LIVE, b.source)
        val expected = EfaParser.notices(efa)
        assertTrue(expected.isNotEmpty())
        assertEquals(expected, b.notices.map { it.copy(validity = null) })
    }

    @Test fun alertsRefreshedOnlyWhenOld() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertC)
        var now = nowLocal()
        val fs = FileSystem.SYSTEM
        val alertDir = dir.path.toPath() / "alerts"
        val store = AlertStore(alertDir, fs, RealtimeClient(http), clock = { now })
        store.refreshIfOld(online = false)
        assertEquals(null, requests["service-alerts"]?.get())
        store.refreshIfOld(online = true)
        store.refreshIfOld(online = true)
        assertEquals(1, requests["service-alerts"]!!.get())
        assertEquals(listOf("stopC"), store.alerts.value.map { it.id })
        now = now.plusMinutes(59)
        store.refreshIfOld(online = true)
        assertEquals(1, requests["service-alerts"]!!.get())
        now = now.plusMinutes(2)
        store.refreshIfOld(online = false)
        assertEquals(1, requests["service-alerts"]!!.get())
        bodies["service-alerts"] = alertsFeed(stopAlertC, routeAlertR)
        store.refreshIfOld(online = true)
        assertEquals(2, requests["service-alerts"]!!.get())
        assertEquals(listOf("stopC", "routeR"), store.alerts.value.map { it.id })
        // A failed fetch keeps what was stored.
        now = now.plusMinutes(61)
        bodies["service-alerts"] = null
        store.refreshIfOld(online = true)
        assertEquals(listOf("stopC", "routeR"), store.alerts.value.map { it.id })
        // A new store reads the saved file (and its fetch time) back.
        val reopened = AlertStore(alertDir, fs, RealtimeClient(http), clock = { now })
        assertEquals(emptyList(), reopened.alerts.value) // nothing read on the constructing thread
        reopened.load()
        assertEquals(listOf("stopC", "routeR"), reopened.alerts.value.map { it.id })
    }

    @Test fun failedAlertFetchBacksOffTenMinutes() = runBlocking {
        bodies["service-alerts"] = null
        var now = nowLocal()
        val store = AlertStore(dir.path.toPath() / "alerts", FileSystem.SYSTEM, RealtimeClient(http), clock = { now })
        store.refreshIfOld(online = true)
        now = now.plusMinutes(9)
        store.refreshIfOld(online = true)
        assertEquals(1, requests["service-alerts"]!!.get())
        now = now.plusMinutes(2)
        store.refreshIfOld(online = true)
        assertEquals(2, requests["service-alerts"]!!.get())
        // After a success the hourly rule applies again.
        bodies["service-alerts"] = alertsFeed(stopAlertC)
        now = now.plusMinutes(11)
        store.refreshIfOld(online = true)
        now = now.plusMinutes(30)
        store.refreshIfOld(online = true)
        assertEquals(3, requests["service-alerts"]!!.get())
        assertEquals(listOf("stopC"), store.alerts.value.map { it.id })
    }

    @Test fun storedAlertsLoadedOnInit() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertE)
        repo.refreshAlerts()
        val again = AppGraph(platform, ReminderAlarms.None, http = http).repository
        assertNull(again.stationAlert("it:1:5"))
        again.init()
        assertEquals("stopE", again.stationAlert("it:1:5")?.id)
    }

    @Test fun readyBeforeStoredAlertsLoaded() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertE)
        repo.refreshAlerts() // a stored alerts.json to read
        val gate = CountDownLatch(1)
        val blocking = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun metadataOrNull(path: Path): FileMetadata? {
                if (path.name == "alerts.json") gate.await()
                return super.metadataOrNull(path)
            }
        }
        val again = Repository(
            platform, TimetableStore(platform.dataDir, platform.cacheDir, platform.settings("timetable_store"), http = http), http,
            alertStore = AlertStore(platform.dataDir, blocking, RealtimeClient(http)),
        )
        val init = launch(Dispatchers.Default) { again.init() }
        try {
            // awaitReady gives up after 5 s on its own; ready must come well before, while alerts are still blocked.
            assertNotNull(withTimeoutOrNull(2_000) { again.awaitReady() })
            assertNull(again.stationAlert("it:1:5"))
        } finally {
            gate.countDown()
        }
        init.join()
        assertEquals("stopE", again.stationAlert("it:1:5")?.id)
    }

    @Test fun storedAlertsDropExpired() = runBlocking {
        val past = epoch(nowLocal()) - 3600
        bodies["service-alerts"] = alertsFeed(stopAlertC, alertJson("old", """{"stop_id":"it:1:3:0:1"}""", "Vorbei", end = past))
        val store = AlertStore(dir.path.toPath() / "alerts", FileSystem.SYSTEM, RealtimeClient(http))
        store.refreshIfOld(online = true)
        assertEquals(listOf("stopC"), store.alerts.value.map { it.id })
    }

    @Test fun stationAlertIgnoresRouteOnly() = runBlocking {
        bodies["service-alerts"] = alertsFeed(routeAlertR, stopAlertE)
        repo.refreshAlerts()
        assertNull(repo.stationAlert("it:1:3")) // served by route r, but no stop-level alert
        assertEquals("stopE", repo.stationAlert("it:1:5")?.id)
    }

    @Test fun vehicleForDeparture() = runBlocking {
        // A minute after t1 left A: the position fits t1's times.
        val now = epoch(LocalDateTime(today, kotlinx.datetime.LocalTime(10, 1)))
        bodies["vehicle-positions"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
              {"id":"v1","vehicle":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},
                "stop_id":"it:1:1:0:1","current_status":"STOPPED_AT","timestamp":$now}},
              {"id":"v2","vehicle":{"trip":{"trip_id":"t1","route_id":"r","start_date":"20000101"},
                "stop_id":"it:1:3:0:1","current_status":"STOPPED_AT","timestamp":$now}}]}
        """
        val d = repo.offlineDepartures("it:1:3", at).items.first()
        val v = assertNotNull(repo.vehicleFor(d))
        assertEquals("it:1:1", v.state.stationGid)
        assertEquals(2, v.stopsAway) // B and C
        // A live departure without a ref is matched through the timetable.
        val live = Departure(d.planned, null, "221", d.mode, "D", stationId = "it:1:3")
        assertEquals(2, repo.vehicleFor(live)?.stopsAway)
        // The leg of a connection resolves the same way.
        val leg = repo.offlineConnections("it:1:3", "it:1:4", at).items.first().legs.first()
        assertEquals(2, repo.vehicleFor(leg)?.stopsAway)
        // One download serves all three (20 s cache).
        assertEquals(1, requests["vehicle-positions"]!!.get())
    }

    // Regression (2026-12-04): some operators' vehicles carry the trip_id of the run one hour earlier. The bus of the
    // 10:00 run (t4b) came as "t4a" (09:00), so the sheet showed no vehicle for a live departure.
    @Test fun vehicleLabelledWithEarlierTripFoundForLiveDeparture() = runBlocking {
        val now = epoch(LocalDateTime(today, kotlinx.datetime.LocalTime(10, 2)))
        bodies["vehicle-positions"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
              {"id":"488","vehicle":{"trip":{"trip_id":"t4a","route_id":"r4","direction_id":0,"start_date":"$ymd","schedule_relationship":"SCHEDULED"},
                "vehicle":{"id":"488","label":"500"},"position":{"latitude":46.95,"longitude":11.95},
                "stop_id":"it:1:10:0:1","current_status":"IN_TRANSIT_TO","timestamp":${now - 60}}}]}
        """
        val tenAtI = LocalDateTime(today, kotlinx.datetime.LocalTime(10, 0))
        // A live departure (EFA, no timetable ref) of line 500 at I, 10:00.
        val live = Departure(tenAtI, tenAtI.plusMinutes(1), "500", Mode.BUS, "J", stationId = "it:1:9", tracked = true)
        val v = assertNotNull(repo.vehicleFor(live))
        assertEquals("it:1:10", v.state.stationGid)
        assertEquals(46.95, v.state.lat)
        assertTrue(v.stopsAway <= 0) // already past I, heading for J
        // At 09:00 the same label is t4a's own bus (correct feeds): not taken for t4b, whose times it does not fit.
        repo.expireVehicleCache()
        val nine = epoch(LocalDateTime(today, kotlinx.datetime.LocalTime(9, 2)))
        bodies["vehicle-positions"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":$nine},"entity":[
              {"id":"488","vehicle":{"trip":{"trip_id":"t4a","route_id":"r4","start_date":"$ymd"},
                "stop_id":"it:1:10:0:1","current_status":"IN_TRANSIT_TO","timestamp":$nine}}]}
        """
        assertNull(repo.vehicleFor(live))
    }

    @Test fun departurePathAsksEfaForTheRun() = runBlocking {
        bodies["XML_STOPSEQCOORD_REQUEST"] = javaClass.getResource("/efa/stopseq_meran_1.json")!!.readText()
        val planned = LocalDateTime(today, kotlinx.datetime.LocalTime(16, 17))
        val d = Departure(
            planned, null, "1", Mode.BUS, "Maria Himmelfahrt", stationId = "it:22021:210",
            lineId = "apb:01M01: :R:26a", tripCode = "141", stopPointId = "it:22021:210:1:5358",
        )
        assertEquals(368, repo.departurePath(d)?.size)
        val p = lastParams["XML_STOPSEQCOORD_REQUEST"]!!
        assertEquals("apb:01M01: :R:26a", p["line"])
        assertEquals("141", p["tripCode"])
        assertEquals("it:22021:210:1:5358", p["stop"])
        assertEquals(ymd, p["date"])
        assertEquals("1617", p["time"])
        assertEquals("WGS84[dd.ddddd]", p["coordOutputFormat"])
        // A timetable departure has no EFA ids: nothing to ask; a failure is no way either.
        assertNull(repo.departurePath(d.copy(lineId = null)))
        assertEquals(1, requests["XML_STOPSEQCOORD_REQUEST"]!!.get())
        bodies["XML_STOPSEQCOORD_REQUEST"] = null
        assertNull(repo.departurePath(d))
    }

    @Test fun vehicleFailureCached() = runBlocking {
        bodies["vehicle-positions"] = null
        val d = repo.offlineDepartures("it:1:3", at).items.first()
        assertNull(repo.vehicleFor(d))
        assertNull(repo.vehicleFor(d))
        assertEquals(1, requests["vehicle-positions"]!!.get())
        Unit
    }

    @Test fun oversizedBodyIsAFailureNotACrash() = runBlocking {
        bodies["service-alerts"] = alertsFeed(stopAlertC)
        var now = nowLocal()
        val store = AlertStore(dir.path.toPath() / "alerts2", FileSystem.SYSTEM, RealtimeClient(http), clock = { now })
        store.refreshIfOld(online = true)
        val before = store.alerts.value
        assertEquals(listOf("stopC"), before.map { it.id })
        bodies["service-alerts"] = "[".repeat(9 * 1024 * 1024)
        now = now.plusMinutes(120)
        store.refreshIfOld(online = true) // returns normally
        assertEquals(2, requests["service-alerts"]!!.get())
        assertEquals(before, store.alerts.value)
        Unit
    }

    @Test fun vehicleForWithoutFeedIsNull() = runBlocking {
        bodies["vehicle-positions"] = null
        val d = repo.offlineDepartures("it:1:3", at).items.first()
        assertNull(repo.vehicleFor(d))
    }

    @Test fun backupDelaysAppliedAfterEfaFailure() = runBlocking<Unit> {
        bodies["XML_DM_REQUEST"] = null
        val feedAt = epoch(nowLocal())
        bodies["trip-updates"] = tripUpdates(120, feedAt)
        val b = repo.departures("it:1:3", at)
        assertEquals(Source.OFFLINE, b.source)
        val d = b.items.first { it.line == "221" && it.planned.date == today }
        assertEquals(d.planned.plusMinutes(2), d.estimated)
        assertTrue(d.tracked)
        assertEquals(Instant.fromEpochSeconds(feedAt).toLocalDateTime(ZONE), b.delaysAt)
        // Tomorrow's run is another trip instance: untouched.
        val tomorrow = b.items.first { it.planned.date != today }
        assertNull(tomorrow.estimated)

        // Connections: boarding stop and arrival both get the propagated delay.
        bodies["XML_TRIP_REQUEST2"] = null
        val c = repo.connections("it:1:3", "it:1:4", at)
        val leg = c.items.first().legs.first()
        assertEquals(leg.from.depPlanned!!.plusMinutes(2), leg.from.depEstimated)
        assertEquals(leg.to.arrPlanned!!.plusMinutes(2), leg.to.arrEstimated)
        assertTrue(leg.tracked)
        assertNotNull(c.delaysAt)
    }

    @Test fun backupDelaysConnectionArrivalPrefersArrivalDelay() = runBlocking {
        bodies["XML_TRIP_REQUEST2"] = null
        bodies["trip-updates"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":${epoch(nowLocal())}},"entity":[
              {"id":"u1","trip_update":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},
                "stop_time_update":[
                  {"stop_sequence":2,"stop_id":"it:1:2:0:1","departure":{"delay":120}},
                  {"stop_sequence":4,"stop_id":"it:1:4:0:1","arrival":{"delay":60},"departure":{"delay":180}}]}}]}
        """
        val leg = repo.connections("it:1:3", "it:1:4", at).items.first().legs.first()
        assertEquals(leg.from.depPlanned!!.plusMinutes(2), leg.from.depEstimated)
        assertEquals(leg.to.arrPlanned!!.plusMinutes(1), leg.to.arrEstimated)
    }

    private fun lateUpdate(delay: Int) = """
        {"header":{"gtfs_realtime_version":"2.0","timestamp":${epoch(nowLocal())}},"entity":[
          {"id":"u3","trip_update":{"trip":{"trip_id":"t3","route_id":"r3","start_date":"${lateStart.date.basicIso()}"},
            "stop_time_update":[{"stop_sequence":1,"stop_id":"it:1:7:0:1","departure":{"delay":$delay}}]}}]}
    """

    @Test fun backupDelaysKeepLateBusOnNowBoard() = runBlocking {
        bodies["XML_DM_REQUEST"] = null
        bodies["XML_TRIP_REQUEST2"] = null
        bodies["trip-updates"] = lateUpdate(480)
        val b = repo.departures("it:1:7", null)
        val late = b.items.first() // due 5 min ago, leaves in about 3: first by estimated time
        assertEquals(lateStart, late.planned)
        assertEquals(lateStart.plusMinutes(8), late.estimated)
        assertNotNull(b.delaysAt)
        assertEquals(b.items.sortedBy { it.effective }, b.items)
        val c = repo.connections("it:1:7", "it:1:8", null)
        assertEquals(lateStart, c.items.first().departure.planned)
        assertEquals(lateStart.plusMinutes(8), c.items.first().departure.depEstimated)
    }

    @Test fun noBackupDelaysNowBoardUnchanged() = runBlocking {
        bodies["XML_DM_REQUEST"] = null
        bodies["XML_TRIP_REQUEST2"] = null
        bodies["trip-updates"] = tripUpdates(120, epoch(nowLocal())) // t1 only: nothing for G
        val b = repo.departures("it:1:7", null)
        assertNull(b.delaysAt)
        assertTrue(b.items.none { it.planned == lateStart })
        assertEquals(repo.offlineDepartures("it:1:7", null).items, b.items)
        val c = repo.connections("it:1:7", "it:1:8", null)
        assertTrue(c.items.none { it.departure.planned == lateStart })
    }

    @Test fun backupDelaysFeedDownLeavesBoard() = runBlocking {
        bodies["XML_DM_REQUEST"] = null
        bodies["trip-updates"] = null
        val plain = repo.offlineDepartures("it:1:3", at)
        assertEquals(plain, repo.withBackupDelays(plain))
        val b = repo.departures("it:1:3", at)
        assertEquals(plain, b.copy(fetchedAt = plain.fetchedAt))
        assertNull(b.delaysAt)
    }

    @Test fun backupDelaysSkippedOffline() = runBlocking {
        platform.online = false
        bodies["trip-updates"] = tripUpdates(120, epoch(nowLocal()))
        val plain = repo.offlineDepartures("it:1:3", at)
        assertEquals(plain, repo.withBackupDelays(plain))
        assertNull(requests["trip-updates"])
    }

    // ---------------------------------------------------------------- every vehicle of the ride's lines (map)

    private fun stop(id: String, name: String) = StopTime(id, name, null, null, at, null)

    @Test fun lineRoutesAreTheLinesRoutesAroundTheRide() = runBlocking {
        val ab = Leg("221", Mode.BUS, "D", stop("it:1:1", "A"), stop("it:1:2", "B"))
        // Both directions and the loop variant of 221 serve A or B; the other town's 221 (r6, E → F) does not.
        assertEquals(listOf(LineRoutes("221", Mode.BUS, setOf("r", "r5"))), repo.lineRoutes(listOf(ab to emptyList())))
        // Over there, it is that town's line only.
        val ef = Leg("221", Mode.BUS, "F", stop("it:1:5", "E"), stop("it:1:6", "F"))
        assertEquals(setOf("r6"), repo.lineRoutes(listOf(ef to emptyList())).single().routeIds)
        // A connection: one entry per line, legs of the same line merged; the stop list counts too; walks are skipped.
        val walk = Leg(null, Mode.WALK, "", stop("it:1:2", "B"), stop("it:1:5", "E"))
        val e300 = Leg("300", Mode.BUS, "F", stop("it:1:5", "E"), stop("it:1:6", "F"))
        val c = repo.lineRoutes(listOf(ab to listOf(stop("it:1:4", "D")), walk to emptyList(), e300 to emptyList(), ab.copy(line = "221") to emptyList()))
        assertEquals(listOf("221" to setOf("r", "r5"), "300" to setOf("r2")), c.map { it.line to it.routeIds })
        // Unknown line name, or a train named 221 (no such route of that mode: the bus routes still count).
        assertTrue(repo.lineRoutes(listOf(ab.copy(line = "999") to emptyList())).isEmpty())
        assertEquals(setOf("r", "r5"), repo.lineRoutes(listOf(ab.copy(mode = Mode.TRAIN) to emptyList())).single().routeIds)
    }

    @Test fun lineVehiclesOfTheRide() = runBlocking {
        val now = epoch(nowLocal())
        fun v(id: String, trip: String, route: String, at: Long, lat: Double = 46.5) = """
            {"id":"$id","vehicle":{"trip":{"trip_id":"$trip","route_id":"$route","start_date":"$ymd"},"vehicle":{"id":"$id","label":"x"},
              "position":{"latitude":$lat,"longitude":11.5},"stop_id":"it:1:2:0:1","current_status":"IN_TRANSIT_TO","timestamp":$at}}"""
        bodies["vehicle-positions"] = """{"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
            ${v("11", "t1", "r", now - 20)}, ${v("12", "t5", "r5", now - 90)}, ${v("16", "t7", "r5", now)},
            ${v("13", "t6", "r6", now)}, ${v("14", "t2", "r2", now)}, ${v("15", "t1", "r", now - 600)}, ${v("17", "zz", "r", now)}]}"""
        val lines = listOf(LineRoutes("221", Mode.BUS, setOf("r", "r5")))
        val own = app.postauto.core.VehicleState("it:1:2", 2, "B", app.postauto.core.VehicleStatus.IN_TRANSIT_TO, nowLocal(), nowLocal(), vehicleId = "11")
        val l = assertNotNull(repo.lineVehicles(lines, listOf(own))).single()
        // Fresh positions on the line's routes only (not 10 min old, not the other town's 221, not line 300).
        assertEquals(listOf("v:11", "v:12", "v:16", "v:17"), l.vehicles.map { it.key })
        assertEquals(listOf(true, false, false, false), l.vehicles.map { it.own })
        // Where they go: the last stop's name, the headsign for the loop, nothing for a trip the timetable lacks.
        assertEquals(listOf("D", "A", "Rundfahrt", null), l.vehicles.map { it.destination })
        assertEquals(1, requests["vehicle-positions"]!!.get())
        // Offline: no request, nothing.
        repo.expireVehicleCache()
        platform.online = false
        assertNull(repo.lineVehicles(lines, emptyList()))
        assertEquals(1, requests["vehicle-positions"]!!.get())
    }

    @Test fun lineBusWithoutGpsIsEstimatedFromItsTimes() = runBlocking {
        val now = epoch(nowLocal())
        val empty = """{"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[]}"""
        val lines = listOf(LineRoutes("400", Mode.BUS, setOf("r3")))
        // t3 left G 5–6 min ago for H (30 min): monitored (trip update) but not in the vehicle feed.
        bodies["vehicle-positions"] = empty
        bodies["trip-updates"] = lateUpdate(0)
        val est = assertNotNull(repo.lineVehicles(lines, emptyList())).single().vehicles.single()
        assertTrue(est.fromTimes)
        assertEquals("t:t3", est.key)
        assertEquals("H", est.destination)
        assertEquals("H", est.stop?.name)
        assertTrue(est.lat > 46.71 && est.lat < 46.73, "about a sixth of the way from G to H: ${est.lat}")
        // 8 min late: it has not left G yet, so there is nothing to place.
        repo.expireVehicleCache()
        bodies["trip-updates"] = lateUpdate(480)
        repo.expireTripUpdatesCache()
        assertTrue(assertNotNull(repo.lineVehicles(lines, emptyList())).single().vehicles.isEmpty())
        // GPS wins: with t3 in the vehicle feed only its GPS position is shown.
        repo.expireVehicleCache()
        repo.expireTripUpdatesCache()
        bodies["trip-updates"] = lateUpdate(0)
        bodies["vehicle-positions"] = """{"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
            {"id":"9","vehicle":{"trip":{"trip_id":"t3","route_id":"r3","start_date":"${lateStart.date.basicIso()}"},"vehicle":{"id":"9"},
              "position":{"latitude":46.75,"longitude":11.75},"stop_id":"it:1:8:0:1","current_status":"IN_TRANSIT_TO","timestamp":$now}}]}"""
        val gps = assertNotNull(repo.lineVehicles(lines, emptyList())).single().vehicles.single()
        assertEquals("v:9", gps.key)
        assertFalse(gps.fromTimes)
    }
}
