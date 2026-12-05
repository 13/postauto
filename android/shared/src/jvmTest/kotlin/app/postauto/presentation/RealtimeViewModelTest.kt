package app.postauto.presentation

import androidx.lifecycle.viewModelScope
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.ZONE
import app.postauto.core.basicIso
import app.postauto.core.minusDays
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import app.postauto.data.AppGraph
import app.postauto.data.Platform
import app.postauto.data.ReminderAlarms
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import okio.Buffer
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The view model's use of the GTFS-RT feeds: bus position while a details sheet is open, backup delays after an
 * EFA failure. Main runs on a virtual clock (the 30 s poll), network and timetable work on real threads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeViewModelTest {
    @TempDir lateinit var dir: File

    private class TestPlatform(root: Path) : Platform {
        private val stores = mutableMapOf<String, Settings>()
        override val dataDir = root / "data"
        override val cacheDir = root / "cache"
        override fun settings(name: String) = stores.getOrPut(name) { MapSettings() }
        override fun language() = "de"
        override fun isOnline() = true
        override fun bundledStations(): BufferedSource = Buffer()
    }

    private val today = nowLocal().date
    private val ymd = today.basicIso()

    /** Trip t1 (route r, line 221) runs daily A 10:00 → B 10:10 → C 10:20 → D 10:30. */
    private val gtfs: ByteArray = run {
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\n" +
                "it:1:1:0:1,A,46.1,11.1\nit:1:2:0:1,B,46.2,11.2\nit:1:3:0:1,C,46.3,11.3\nit:1:4:0:1,D,46.4,11.4",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${today.minusDays(1).basicIso()},${LocalDate(today.year + 1, today.month, 1).basicIso()}",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\nr,D,t1,D",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" +
                "t1,10:00:00,10:00:00,it:1:1:0:1,1\nt1,10:10:00,10:10:00,it:1:2:0:1,2\n" +
                "t1,10:20:00,10:20:00,it:1:3:0:1,3\nt1,10:30:00,10:30:00,it:1:4:0:1,4",
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

    /** Body per realtime feed / EFA endpoint; missing or null = HTTP 500. */
    private val bodies = ConcurrentHashMap<String, String>()
    private val requests = ConcurrentHashMap<String, AtomicInteger>()

    /** A feed whose gate is set answers only once the gate is completed. */
    private val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /** `itdTripDateTimeDepArr` of the last EFA trip request. */
    @Volatile private var tripDepArr: String? = null
    @Volatile private var tripTime: String? = null

    /** What was on screen when trip updates were requested. */
    @Volatile private var sourceAtTripUpdates: Source? = null

    init {
        bodies["service-alerts"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":${epoch(nowLocal())}},"entity":[
              {"id":"a1","alert":{"informed_entity":[{"stop_id":"it:1:3:0:1"}],"effect":"DETOUR",
                "header_text":{"translation":[{"text":"C verlegt","language":"de"}]}}}]}
        """
    }

    private fun count(key: String) = requests[key]?.get() ?: 0

    private fun MockRequestHandleScope.answer(req: HttpRequestData): HttpResponseData {
        val path = req.url.encodedPath
        val key = listOf("service-alerts", "trip-updates", "vehicle-positions", "XML_DM_REQUEST", "XML_TRIP_REQUEST2")
            .firstOrNull { path.endsWith(it) }
            ?: return respond(gtfs, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, gtfs.size.toString()))
        requests.getOrPut(key) { AtomicInteger() }.incrementAndGet()
        if (key == "trip-updates") sourceAtTripUpdates = if (::vm.isInitialized) vm.state.value.source else null
        if (key == "XML_TRIP_REQUEST2") {
            tripDepArr = req.url.parameters["itdTripDateTimeDepArr"]
            tripTime = req.url.parameters["itdTime"]
        }
        // EFA departures can also be keyed per station ("XML_DM_REQUEST@it:1:3"), to tell one board from another.
        val station = if (key == "XML_DM_REQUEST") "$key@${req.url.parameters["name_dm"]}" else key
        (gates[station] ?: gates[key])?.let { runBlocking { it.await() } }
        val body = bodies[station] ?: bodies[key] ?: return respond("boom", HttpStatusCode.InternalServerError)
        return respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private val scheduler = TestCoroutineScheduler()
    private lateinit var graph: AppGraph
    private lateinit var vm: MainViewModel

    /** The clock of the vehicle poll's window: t1 runs at 10:00-10:30, so by default the ride is under way. */
    @Volatile private var pollNow = LocalDateTime(today, LocalTime(10, 0))

    @BeforeEach fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        graph = AppGraph(TestPlatform(dir.path.toPath()), ReminderAlarms.None, http = HttpClient(MockEngine { answer(it) }))
        runBlocking {
            graph.repository.init()
            graph.store.update(force = true)
        }
        vm = MainViewModel(graph, AppActions.None, clock = { pollNow })
        scheduler.runCurrent()
    }

    @AfterEach fun tearDown() {
        vm.viewModelScope.cancel()
        settle { vm.viewModelScope.coroutineContext.job.isCompleted }
        Dispatchers.resetMain()
    }

    /** Runs Main's due work until [done] (real IO threads resume coroutines on Main meanwhile). */
    private fun settle(done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (true) {
            scheduler.runCurrent()
            if (done()) return
            check(System.nanoTime() < end) { "timed out" }
            Thread.sleep(5)
        }
    }

    /** A failed vehicle download is cached for 5 s (real time); tests forget it to let the next poll ask again. */
    private fun expireVehicles() = runBlocking { graph.repository.expireVehicleCache() }

    /** Lets Main run for a while without a condition (to show that something does *not* happen). */
    private fun idle() {
        repeat(40) { scheduler.runCurrent(); Thread.sleep(5) }
    }

    /**
     * Moves virtual time on second by second until a vehicle download was asked for, at most [seconds]. Real IO threads
     * answer between the steps; one big jump lets the download's virtual deadline run out before they do.
     */
    private fun advanceUntilPolled(seconds: Int) {
        repeat(seconds) {
            if (count("vehicle-positions") >= 1) return
            expireVehicles() // a download the big jump cut short is remembered as failed for 5 s of real time
            scheduler.advanceTimeBy(1_000)
            scheduler.runCurrent()
            Thread.sleep(10)
        }
        settle { count("vehicle-positions") >= 1 }
    }

    private fun epoch(t: LocalDateTime) = t.toInstant(ZONE).epochSeconds

    /** t1's bus at [stopId], a minute after t1's time there (A 10:00, B 10:10 …): a position that fits the trip. */
    private fun positions(stopId: String): String {
        val n = stopId.split(':')[2].toInt()
        val now = epoch(LocalDateTime(today, LocalTime(10, (n - 1) * 10 + 1)))
        return """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
              {"id":"v1","vehicle":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},
                "stop_id":"$stopId","current_status":"STOPPED_AT","timestamp":$now}}]}
        """
    }

    private fun tripUpdates(delay: Int) = """
        {"header":{"gtfs_realtime_version":"2.0","timestamp":${epoch(nowLocal())}},"entity":[
          {"id":"u1","trip_update":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},
            "stop_time_update":[{"stop_sequence":2,"stop_id":"it:1:2:0:1","departure":{"delay":$delay}}]}}]}
    """

    /** Shows departures from C on [day] at 09:00 and waits for the load to finish. */
    private fun board(day: LocalDate = today, to: Station? = null) {
        vm.setTime(LocalDateTime(day, LocalTime(9, 0)))
        if (to != null) vm.pick(PickTarget.TO, to)
        vm.pick(PickTarget.FROM, Station("it:1:3", "C"))
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source != null }
    }

    @Test fun pollingStartsAndStopsWithSheet() {
        board()
        val d = vm.state.value.departures.first { it.line == "221" }
        // A failed fetch is cached for 5 s; the test expires it before each poll.
        vm.showDetails(d)
        settle { count("vehicle-positions") == 1 && vm.details.value?.loading == false }
        assertTrue(vm.details.value!!.vehicles.isEmpty())
        idle()
        assertEquals(1, count("vehicle-positions")) // nothing more before 30 s

        bodies["vehicle-positions"] = positions("it:1:1:0:1")
        expireVehicles()
        scheduler.advanceTimeBy(30_000)
        settle { vm.details.value?.vehicles?.isNotEmpty() == true }
        assertEquals(2, count("vehicle-positions"))
        val v = assertNotNull(vm.details.value!!.vehicles[0])
        assertEquals("it:1:1", v.state.stationGid)
        assertEquals(2, v.stopsAway)

        vm.hideDetails()
        bodies.remove("vehicle-positions")
        scheduler.advanceTimeBy(120_000)
        idle()
        assertEquals(2, count("vehicle-positions"))
        assertNull(vm.details.value)
    }

    @Test fun lineVehiclesOnlyWhileTheMapIsOpen() {
        val now = epoch(LocalDateTime(today, LocalTime(10, 1)))
        // The rider's bus (t1 at A) and another bus of line 221 out on the line.
        bodies["vehicle-positions"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
              {"id":"1","vehicle":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},"vehicle":{"id":"1"},
                "position":{"latitude":46.1,"longitude":11.1},"stop_id":"it:1:1:0:1","current_status":"STOPPED_AT","timestamp":$now}},
              {"id":"2","vehicle":{"trip":{"trip_id":"t9","route_id":"r","start_date":"$ymd"},"vehicle":{"id":"2"},
                "position":{"latitude":46.35,"longitude":11.35},"stop_id":"it:1:4:0:1","current_status":"IN_TRANSIT_TO","timestamp":${now - 30}}}]}
        """
        board()
        val d = vm.state.value.departures.first { it.line == "221" }
        vm.showDetails(d)
        settle { vm.details.value?.vehicles?.isNotEmpty() == true && vm.details.value?.loading == false }
        assertNull(vm.details.value!!.lineVehicles) // map closed: only the rider's bus
        assertEquals(1, count("vehicle-positions"))

        vm.mapOpened() // polls right away (from the 20 s cache here: no extra download)
        scheduler.runCurrent()
        settle { vm.details.value?.lineVehicles != null }
        assertEquals(1, count("vehicle-positions"))
        val m = assertNotNull(rideMap(vm.details.value!!))
        assertEquals(listOf("v:2"), m.others.map { it.key })
        assertEquals(30, m.others.single().ageSeconds)
        assertEquals(listOf("221" to 2), m.lineCounts.map { it.line to it.count })
        assertEquals(1, m.vehicles.size) // the rider's own, highlighted as before

        expireVehicles()
        scheduler.advanceTimeBy(30_000) // with the regular poll
        settle { count("vehicle-positions") == 2 }
        idle() // that poll finishes (and waits for the next) before the map closes
        assertNotNull(vm.details.value!!.lineVehicles)

        vm.mapClosed()
        assertNull(vm.details.value!!.lineVehicles)
        expireVehicles()
        scheduler.advanceTimeBy(30_000)
        settle { count("vehicle-positions") == 3 && vm.details.value?.vehicles?.isNotEmpty() == true }
        idle()
        assertNull(vm.details.value!!.lineVehicles)
    }

    @Test fun noPollingWhileNotVisible() {
        bodies["vehicle-positions"] = positions("it:1:1:0:1")
        board()
        val d = vm.state.value.departures.first { it.line == "221" }
        vm.setVisible(false) // app in the background before the sheet opens: no request at all
        vm.showDetails(d)
        settle { vm.details.value?.loading == false }
        scheduler.advanceTimeBy(120_000)
        idle()
        assertEquals(0, count("vehicle-positions"))

        vm.setVisible(true) // back: polls right away
        scheduler.runCurrent()
        settle { vm.details.value?.vehicles?.isNotEmpty() == true }
        assertEquals(1, count("vehicle-positions"))

        vm.setVisible(false) // leaves again: position cleared, no more requests
        scheduler.runCurrent()
        assertTrue(vm.details.value!!.vehicles.isEmpty())
        scheduler.advanceTimeBy(120_000)
        idle()
        assertEquals(1, count("vehicle-positions"))
        assertTrue(vm.details.value!!.vehicles.isEmpty())

        vm.setVisible(true) // shown again right away (from the repository's 20 s cache here)
        scheduler.runCurrent()
        settle { vm.details.value?.vehicles?.isNotEmpty() == true }
    }

    @Test fun newDetailsReplaceThePoll() {
        board()
        val d = vm.state.value.departures.first { it.line == "221" }
        vm.showDetails(d)
        settle { count("vehicle-positions") == 1 }
        expireVehicles()
        vm.showDetails(d) // starts its own poll right away, the old one is gone
        settle { count("vehicle-positions") == 2 }
        expireVehicles()
        scheduler.advanceTimeBy(30_000)
        settle { count("vehicle-positions") == 3 }
        idle()
        assertEquals(3, count("vehicle-positions"))
    }

    @Test fun noPollingForAnotherDay() {
        val tomorrow = today.plus(DatePeriod(days = 1))
        board(day = tomorrow)
        val d = vm.state.value.departures.first { it.line == "221" }
        assertEquals(tomorrow, d.planned.date)
        vm.showDetails(d)
        settle { vm.details.value?.loading == false }
        scheduler.advanceTimeBy(60_000)
        idle()
        assertEquals(0, count("vehicle-positions"))
    }

    @Test fun detailsForRideThreeHoursAheadDoesNotPoll() {
        // C's departure is 10:20; the window opens 30 min before it (09:50).
        pollNow = LocalDateTime(today, LocalTime(7, 20))
        board()
        vm.showDetails(vm.state.value.departures.first { it.line == "221" })
        settle { vm.details.value?.loading == false }
        scheduler.advanceTimeBy(5 * 60_000)
        idle()
        assertEquals(0, count("vehicle-positions"))
        pollNow = pollNow.plusMinutes(5 + 2 * 60 + 26) // the wall clock moves with the virtual one
        scheduler.advanceTimeBy(2 * 3_600_000L + 26 * 60_000) // 29 min before the departure
        advanceUntilPolled(60) // the wait looks at the clock once a minute
    }

    @Test fun pollStartsAfterWindowOpensDespiteLongWait() {
        // 2 h ahead: the window opens at 09:50. The wall clock jumps over it together with the virtual one, as after a
        // sleep in which a long delay would have stood still.
        pollNow = LocalDateTime(today, LocalTime(8, 20))
        board()
        vm.showDetails(vm.state.value.departures.first { it.line == "221" })
        settle { vm.details.value?.loading == false }
        idle()
        assertEquals(0, count("vehicle-positions"))
        pollNow = pollNow.plusMinutes(2 * 60)
        scheduler.advanceTimeBy(2 * 3_600_000L)
        advanceUntilPolled(60)
    }

    @Test fun pollWindowFollowsTheLoadedStops() {
        // The departure alone (C, 10:20) closes the window at 11:00; the stops reach D at 10:30, so with them it stays
        // open until 11:10. (The offline stop list starts at the boarding stop, so a start before the departure cannot
        // be shown with these fakes; the start is taken from the same window.)
        pollNow = LocalDateTime(today, LocalTime(11, 5))
        board()
        vm.showDetails(vm.state.value.departures.first { it.line == "221" })
        settle { count("vehicle-positions") >= 1 }
    }

    @Test fun connectionDetailsPollRideLegs() {
        bodies["vehicle-positions"] = positions("it:1:2:0:1")
        board(to = Station("it:1:4", "D"))
        val c = vm.state.value.connections.first()
        vm.showDetails(c)
        settle { vm.details.value?.vehicles?.isNotEmpty() == true }
        assertEquals(setOf(0), vm.details.value!!.vehicles.keys)
        assertEquals(1, vm.details.value!!.vehicles[0]!!.stopsAway)
    }

    @Test fun backupDelaysOnlyAfterEfaFailure() {
        // EFA fails: the timetable is shown first, then the GTFS-RT delays.
        bodies["trip-updates"] = tripUpdates(120)
        board()
        settle { vm.state.value.delaysAt != null }
        assertEquals(1, count("trip-updates"))
        assertEquals(Source.OFFLINE, sourceAtTripUpdates)
        val s = vm.state.value
        assertEquals(Source.OFFLINE, s.source)
        val d = s.departures.first { it.line == "221" }
        assertEquals(d.planned.plusMinutes(2), d.estimated)
        assertTrue(d.tracked)

        // EFA answers (with departures or empty): trip updates are never fetched, and old delays are gone.
        bodies["XML_DM_REQUEST"] = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText()
        vm.refresh()
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source == Source.LIVE }
        assertNull(vm.state.value.delaysAt)
        bodies["XML_DM_REQUEST"] = """{"stopEvents":[]}"""
        vm.setTime(LocalDateTime(today, LocalTime(9, 1)))
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source == Source.OFFLINE }
        idle()
        assertEquals(1, count("trip-updates"))
        assertNull(vm.state.value.delaysAt)
        assertNull(vm.state.value.problem)
    }

    @Test fun secondPhaseFailureKeepsFirstBoard() {
        val uncaught = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val thread = Thread.currentThread()
        val previous = thread.uncaughtExceptionHandler
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            // The EFA answer is held (it will be a failure) while the timetable disappears: the first board is
            // already shown, then the second phase's offline read throws.
            val gate = CompletableDeferred<Unit>()
            gates["XML_DM_REQUEST"] = gate
            bodies["trip-updates"] = tripUpdates(120)
            vm.setTime(LocalDateTime(today, LocalTime(9, 0)))
            vm.pick(PickTarget.FROM, Station("it:1:3", "C"))
            scheduler.runCurrent()
            settle { count("XML_DM_REQUEST") == 1 && vm.state.value.departures.isNotEmpty() }
            File(dir, "data/timetable.db").delete()
            runBlocking { graph.repository.store.open() }
            gate.complete(Unit)
            settle { !vm.state.value.loading }
            idle()
            assertTrue(vm.state.value.departures.isNotEmpty())
            assertEquals(false, vm.state.value.loading)
            assertTrue(uncaught.isEmpty(), "uncaught: $uncaught")
        } finally {
            thread.uncaughtExceptionHandler = previous
        }
    }

    @Test fun loadMoreDroppedAfterStationChange() {
        val a = Station("it:1:3", "C")
        val b = Station("it:1:2", "B")
        val fixture = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText()
        // A's board is live; its next page (an hour later, so nothing is deduplicated) is held. B has no EFA: timetable.
        bodies["XML_DM_REQUEST@${a.id}"] = fixture
        board()
        assertEquals(Source.LIVE, vm.state.value.source)
        bodies["XML_DM_REQUEST@${a.id}"] = fixture.replace("T16:", "T17:")
        val gate = CompletableDeferred<Unit>()
        gates["XML_DM_REQUEST@${a.id}"] = gate
        vm.loadMore()
        scheduler.runCurrent()
        settle { vm.state.value.loadingMore && count("XML_DM_REQUEST") == 2 }
        vm.pick(PickTarget.FROM, b)
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source == Source.OFFLINE }
        assertFalse(vm.state.value.loadingMore)
        gate.complete(Unit)
        idle()
        val s = vm.state.value
        assertTrue(s.departures.isNotEmpty())
        // Rows of A come from the EFA fixture (line 221 is B's timetable): none may be on B's board.
        assertTrue(s.departures.all { it.line == "221" }, "A's rows leaked: ${s.departures.map { it.line to it.stationId }}")
        assertFalse(s.loadingMore)
    }

    @Test fun nowBoardKeepsBackupDelaysAcrossRefreshes() {
        // Delays for today's and tomorrow's run, so whichever is next from C gets one.
        val now = epoch(nowLocal())
        val tomorrow = today.plus(DatePeriod(days = 1)).basicIso()
        bodies["trip-updates"] = """
            {"header":{"gtfs_realtime_version":"2.0","timestamp":$now},"entity":[
              {"id":"u1","trip_update":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$ymd"},
                "stop_time_update":[{"stop_sequence":2,"stop_id":"it:1:2:0:1","departure":{"delay":120}}]}},
              {"id":"u2","trip_update":{"trip":{"trip_id":"t1","route_id":"r","start_date":"$tomorrow"},
                "stop_time_update":[{"stop_sequence":2,"stop_id":"it:1:2:0:1","departure":{"delay":120}}]}}]}
        """
        vm.pick(PickTarget.FROM, Station("it:1:3", "C")) // time = now
        scheduler.runCurrent()
        settle { !vm.state.value.loading && !vm.state.value.liveLoading && vm.state.value.delaysAt != null }
        assertEquals(1, count("trip-updates"))

        // Every board published from here on (EFA keeps failing) must keep its delays.
        val lost = java.util.concurrent.atomic.AtomicBoolean(false)
        val watch = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch {
            vm.state.collect { s -> if (s.departures.isNotEmpty() && s.delaysAt == null) lost.set(true) }
        }
        try {
            repeat(2) { i ->
                val efa = count("XML_DM_REQUEST")
                vm.autoRefresh()
                scheduler.runCurrent()
                settle { count("XML_DM_REQUEST") == efa + 1 && !vm.state.value.liveLoading }
                idle()
                assertEquals(false, lost.get(), "refresh ${i + 1} showed the board without delays")
            }
        } finally {
            watch.cancel()
        }
        assertEquals(1, count("trip-updates")) // cached for 60 s
        assertNotNull(vm.state.value.delaysAt)
    }

    /** A live "now" board of station C from the EFA fixture; returns the fixture text. */
    private fun liveNowBoard(): String {
        // Dated tomorrow, so the "now" board does not drop the rows as already departed.
        val fixture = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText().replace("2026-12-01", today.plus(DatePeriod(days = 1)).toString())
        bodies["XML_DM_REQUEST"] = fixture
        vm.pick(PickTarget.FROM, Station("it:1:3", "C")) // time = now
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source == Source.LIVE }
        return fixture
    }

    @Test fun autoRefreshKeepsLoadedMore() {
        val fixture = liveNowBoard()
        bodies["XML_DM_REQUEST"] = fixture.replace("T16:", "T17:")
        // "Later" shows the loaded rows three at a time and fetches once they run out.
        repeat(30) {
            if (count("XML_DM_REQUEST") < 2) {
                vm.loadMore()
                scheduler.runCurrent()
                settle { !vm.state.value.loadingMore }
            }
        }
        settle { count("XML_DM_REQUEST") >= 2 && !vm.state.value.loadingMore }
        val requested = count("XML_DM_REQUEST")
        val n = vm.state.value.departures.size
        val shown = vm.state.value.shownDepartures.size
        assertTrue(n > 1)
        bodies["XML_DM_REQUEST"] = fixture
        vm.autoRefresh()
        scheduler.runCurrent()
        settle { count("XML_DM_REQUEST") == requested + 1 && !vm.state.value.loading && !vm.state.value.liveLoading }
        assertTrue(vm.state.value.departures.size >= n, "board shrank from $n to ${vm.state.value.departures.size}")
        assertEquals(shown, vm.state.value.shownDepartures.size, "the refresh kept the rows the user asked for")
        assertEquals(vm.state.value.departures.map { it.planned }.sorted(), vm.state.value.departures.map { it.planned })
    }

    @Test fun autoRefreshSkippedWhileLoadingMore() {
        val fixture = liveNowBoard()
        val before = vm.state.value.departures.size
        bodies["XML_DM_REQUEST"] = fixture.replace("T16:", "T17:")
        val gate = CompletableDeferred<Unit>()
        gates["XML_DM_REQUEST"] = gate
        vm.loadMore()
        scheduler.runCurrent()
        settle { vm.state.value.loadingMore && count("XML_DM_REQUEST") == 2 }
        vm.autoRefresh()
        idle()
        assertEquals(2, count("XML_DM_REQUEST"))
        gate.complete(Unit)
        settle { !vm.state.value.loadingMore }
        assertTrue(vm.state.value.departures.size > before)
    }

    @Test fun loadMoreFailureIsLoggedAndClearsFlag() {
        liveNowBoard()
        val err = java.io.ByteArrayOutputStream()
        val old = System.err
        System.setErr(java.io.PrintStream(err, true))
        try {
            // EFA answers 500 and the timetable is gone: the page request throws.
            bodies.remove("XML_DM_REQUEST")
            File(dir, "data/timetable.db").delete()
            runBlocking { graph.repository.store.open() }
            vm.loadMore()
            scheduler.runCurrent()
            settle { count("XML_DM_REQUEST") == 2 && !vm.state.value.loadingMore }
            idle()
        } finally {
            System.setErr(old)
        }
        assertFalse(vm.state.value.loadingMore)
        assertEquals(1, err.toString().lines().count { "load more failed" in it }, err.toString())
    }

    @Test fun realtimeFailureIsSilent() {
        board() // EFA, trip updates and positions all answer 500
        assertNull(vm.state.value.problem)
        assertNull(vm.state.value.delaysAt)
        assertEquals(Source.OFFLINE, vm.state.value.source)
        assertTrue(vm.state.value.departures.isNotEmpty())
        val d = vm.state.value.departures.first { it.line == "221" }
        vm.showDetails(d)
        settle { count("vehicle-positions") == 1 && vm.details.value?.loading == false }
        bodies["vehicle-positions"] = "not json {"
        expireVehicles()
        scheduler.advanceTimeBy(30_000)
        settle { count("vehicle-positions") == 2 }
        idle()
        assertTrue(vm.details.value!!.vehicles.isEmpty())
        assertTrue(vm.details.value!!.legs.first().second.isNotEmpty())
        assertNull(vm.state.value.problem)
        expireVehicles()
        scheduler.advanceTimeBy(30_000)
        settle { count("vehicle-positions") == 3 } // still polling
    }

    @Test fun stationAlertDelegates() {
        board() // load() refreshed the stored alerts beside the board
        settle { vm.stationAlert("it:1:3") != null }
        assertEquals("a1", vm.stationAlert("it:1:3")?.id)
        assertNull(vm.stationAlert("it:1:4"))
    }

    @Test fun arriveByOnlyWithChosenTimeAndDestination() {
        val d = Station("it:1:4", "D")
        vm.pick(PickTarget.FROM, Station("it:1:3", "C"))
        vm.setTime(LocalDateTime(today, LocalTime(10, 30)), arriveBy = true)
        assertFalse(vm.state.value.arriveBy) // no destination: departures, arrive-by means nothing
        vm.pick(PickTarget.TO, d)
        vm.setTime(LocalDateTime(today, LocalTime(10, 30)), arriveBy = true)
        assertTrue(vm.state.value.arriveBy)
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source != null && tripDepArr != null }
        assertEquals("arr", tripDepArr) // EFA asked for an arrival time
        // EFA fails: the timetable's run C 10:20 → D 10:30 arrives exactly at the target.
        assertEquals(listOf(LocalDateTime(today, LocalTime(10, 30))), vm.state.value.connections.map { it.arrival.planned })

        vm.setTime(LocalDateTime(today, LocalTime(10, 29)), arriveBy = true)
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source != null }
        // Arrives a minute late; yesterday's run is more than 12 h before.
        assertTrue(vm.state.value.connections.isEmpty())

        vm.clearTo()
        assertFalse(vm.state.value.arriveBy)
        vm.pick(PickTarget.TO, d)
        assertFalse(vm.state.value.arriveBy)
        vm.setTime(null, arriveBy = true) // "now" always departs
        assertFalse(vm.state.value.arriveBy)
        scheduler.runCurrent()
        settle { !vm.state.value.loading && tripDepArr == "dep" }
    }

    @Test fun earlierPrependsDepartures() {
        board() // C from 09:00: today's 10:20 run first
        val before = vm.state.value.departures
        assertEquals(LocalDateTime(today, LocalTime(10, 20)), before.first().planned)
        vm.loadEarlier()
        scheduler.runCurrent()
        settle { !vm.state.value.loadingEarlier }
        val after = vm.state.value.departures
        // Only one run a day: the window widened back to yesterday's run, put in front of the unchanged board.
        assertEquals(LocalDateTime(today.minusDays(1), LocalTime(10, 20)), after.first().planned)
        assertEquals(before, after.drop(1))
        assertEquals(after.size, after.map { it.planned to it.line }.distinct().size)

        // Again: nothing before the day before yesterday's start of service, the board stays as it is.
        vm.loadEarlier()
        scheduler.runCurrent()
        settle { !vm.state.value.loadingEarlier }
        assertEquals(after, vm.state.value.departures)
    }

    @Test fun earlierKeptByAutoRefresh() {
        val fixture = liveNowBoard()
        val before = vm.state.value.departures
        bodies["XML_DM_REQUEST"] = fixture.replace("T16:", "T15:") // three rows an hour earlier, one the same
        vm.loadEarlier()
        scheduler.runCurrent()
        settle { count("XML_DM_REQUEST") == 2 && !vm.state.value.loadingEarlier }
        val paged = vm.state.value.departures
        assertEquals(before.size + 3, paged.size)
        assertEquals(before, paged.drop(3))
        bodies["XML_DM_REQUEST"] = fixture
        vm.autoRefresh()
        scheduler.runCurrent()
        settle { count("XML_DM_REQUEST") == 3 && !vm.state.value.loading && !vm.state.value.liveLoading }
        assertEquals(paged.map { it.planned }, vm.state.value.departures.map { it.planned })
    }

    @Test fun earlierDroppedAfterStationChange() {
        val fixture = liveNowBoard()
        // A's earlier page is held; B has no EFA (timetable, line 221 only).
        bodies.remove("XML_DM_REQUEST")
        bodies["XML_DM_REQUEST@it:1:3"] = fixture.replace("T16:", "T15:")
        val gate = CompletableDeferred<Unit>()
        gates["XML_DM_REQUEST@it:1:3"] = gate
        vm.loadEarlier()
        scheduler.runCurrent()
        settle { vm.state.value.loadingEarlier && count("XML_DM_REQUEST") == 2 }
        vm.pick(PickTarget.FROM, Station("it:1:2", "B"))
        scheduler.runCurrent()
        settle { !vm.state.value.loading && vm.state.value.source == Source.OFFLINE }
        assertFalse(vm.state.value.loadingEarlier)
        gate.complete(Unit)
        idle()
        val s = vm.state.value
        assertTrue(s.departures.isNotEmpty())
        assertTrue(s.departures.all { it.line == "221" }, "A's rows leaked: ${s.departures.map { it.line }}")
        assertFalse(s.loadingEarlier)
    }

    /** An EFA trip answer with one direct C → D journey per (departure, arrival) pair, today. */
    private fun journeys(vararg runs: Pair<LocalTime, LocalTime>): String = runs.joinToString(",", """{"journeys":[""", "]}") { (dep, arr) ->
        fun iso(t: LocalTime) = LocalDateTime(today, t).toInstant(ZONE).toString()
        """{"legs":[{"origin":{"id":"it:1:3:0:1","name":"C","departureTimePlanned":"${iso(dep)}"},
            "destination":{"id":"it:1:4:0:1","name":"D","arrivalTimePlanned":"${iso(arr)}"},
            "transportation":{"number":"9","product":{"class":5},"destination":{"name":"D"}}}]}"""
    }

    @Test fun earlierConnectionsArriveByFirstShown() {
        bodies["XML_TRIP_REQUEST2"] = journeys(LocalTime(10, 0) to LocalTime(10, 30), LocalTime(11, 0) to LocalTime(11, 30))
        board(to = Station("it:1:4", "D"))
        assertEquals(Source.LIVE, vm.state.value.source)
        val before = vm.state.value.connections
        assertEquals("dep", tripDepArr)
        // Earlier: arrive by the first arrival (10:30); 09:30 → 10:40 arrives too late, 10:00 is already shown.
        bodies["XML_TRIP_REQUEST2"] = journeys(
            LocalTime(9, 0) to LocalTime(9, 28), LocalTime(9, 30) to LocalTime(10, 40), LocalTime(10, 0) to LocalTime(10, 30),
        )
        vm.loadEarlier()
        scheduler.runCurrent()
        // One new connection is fewer than the three a tap shows: asked again, by its arrival (09:28), nothing more.
        settle { count("XML_TRIP_REQUEST2") == 3 && !vm.state.value.loadingEarlier }
        assertEquals("arr", tripDepArr)
        assertEquals("0928", tripTime)
        val s = vm.state.value
        assertEquals(listOf(LocalTime(9, 0), LocalTime(10, 0), LocalTime(11, 0)), s.connections.map { it.departure.planned!!.time })
        assertEquals(before, s.connections.drop(1))
    }

    @Test fun lineFilterSavedWithFavouriteAndAppliedOnOpen() {
        board()
        val c = vm.state.value.from!!
        val key = lineKey(vm.state.value.departures.first { it.line == "221" })
        vm.toggleFavorite()
        vm.toggleLine(key)
        vm.toggleLine("999|Nowhere") // kept as a chip without rows
        val s = vm.state.value
        assertEquals(setOf(key, "999|Nowhere"), s.lines)
        assertTrue(s.shownDepartures.isNotEmpty() && s.shownDepartures.all { lineKey(it) in s.lines })
        assertEquals(listOf(key, "999|Nowhere"), s.lineChips.map { it.key })
        assertTrue(s.lineChips.all { it.selected })
        // Saved on the existing favourite: no second one.
        assertEquals(listOf(setOf(key, "999|Nowhere")), graph.prefs.favorites.value.map { it.lines })
        assertTrue(graph.prefs.isFavorite(c, null))

        // Another stop starts unfiltered; opening the favourite applies its filter again.
        vm.pick(PickTarget.FROM, Station("it:1:2", "B"))
        assertTrue(vm.state.value.lines.isEmpty())
        vm.openFavorite(graph.prefs.favorites.value.single())
        assertEquals(setOf(key, "999|Nowhere"), vm.state.value.lines)
        vm.clearLines()
        assertTrue(graph.prefs.favorites.value.single().lines.isEmpty())
        assertEquals(vm.state.value.departures, vm.state.value.shownDepartures)
    }

    @Test fun lineFilterOfASearchIsRestoredAndCarriedIntoANewFavourite() {
        board()
        vm.toggleLine("221|D")
        assertEquals(setOf("221|D"), graph.prefs.lastSearch?.lines)
        // A destination set and cleared again keeps the stop's filter; connections show no chips.
        vm.pick(PickTarget.TO, Station("it:1:4", "D"))
        assertTrue(vm.state.value.lineChips.isEmpty())
        vm.clearTo()
        assertEquals(setOf("221|D"), vm.state.value.lines)
        // Restart: restored from the last search.
        val again = MainViewModel(graph, AppActions.None)
        assertEquals(setOf("221|D"), again.state.value.lines)
        again.viewModelScope.cancel()
        vm.toggleFavorite()
        assertEquals(setOf("221|D"), graph.prefs.favorites.value.single().lines)
    }
}
