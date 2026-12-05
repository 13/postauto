package app.postauto.presentation

import androidx.lifecycle.viewModelScope
import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.basicIso
import app.postauto.core.hm
import app.postauto.core.minusDays
import app.postauto.core.nowLocal
import app.postauto.data.AppGraph
import app.postauto.data.Platform
import app.postauto.data.ReminderAlarms
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The walk row on the board: Meran Bahnhof → Theaterplatz (720 m) live with EFA's walk-only journey (recorded answers)
 * and offline with the estimate; Bahnhof → Bozen stays as it was; two stops 100 m apart leave only the walk.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WalkViewModelTest {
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

    private val bahnhof = Station("it:22021:210", "Meran, Bahnhof Meran")
    private val theater = Station("it:22021:2014", "Meran, Theaterplatz")
    private val bozen = Station("it:22021:468", "Bozen, Bahnhof")
    private val u = Station("it:9:3", "U")
    private val v = Station("it:9:4", "V")

    private val gtfs: ByteArray = run {
        val trips = StringBuilder("route_id,service_id,trip_id,trip_headsign\n")
        val times = StringBuilder("trip_id,arrival_time,departure_time,stop_id,stop_sequence\n")
        fun hms(m: Int) = "%02d:%02d:00".format(m / 60, m % 60)
        fun trip(route: String, id: String, minute: Int, from: String, to: String, ride: Int) {
            trips.append("$route,D,$id,X\n")
            times.append("$id,${hms(minute)},${hms(minute)},$from,1\n$id,${hms(minute + ride)},${hms(minute + ride)},$to,2\n")
        }
        // Line 1 Bahnhof → Theaterplatz every 5 min, 3 min ride; line 201 to Bozen every 30 min; line 3 U → V every 10 min.
        (0 until 24 * 60 step 5).forEach { trip("r1", "a$it", it, "it:22021:210:0:1", "it:22021:2014:0:1", 3) }
        (0 until 24 * 60 step 30).forEach { trip("r2", "b$it", it, "it:22021:210:0:1", "it:22021:468:0:1", 40) }
        (0 until 24 * 60 step 10).forEach { trip("r3", "c$it", it, "it:9:3:0:1", "it:9:4:0:1", 2) }
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\n" +
                "it:22021:210:0:1,Bahnhof,46.672767,11.149555\nit:22021:2014:0:1,Theaterplatz,46.670877,11.158631\n" +
                "it:22021:468:0:1,Bozen,46.4967,11.3579\nit:9:3:0:1,U,46.6700,11.1600\nit:9:4:0:1,V,46.6709,11.1600",
            "routes.txt" to "route_id,route_short_name,route_type\nr1,1,3\nr2,201,3\nr3,3,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${today.minusDays(1).basicIso()},${LocalDate(today.year + 1, today.month, 1).basicIso()}",
            "trips.txt" to trips.toString().trim(),
            "stop_times.txt" to times.toString().trim(),
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

    /** The trip planner's answer; null = EFA fails (the timetable is shown). */
    @Volatile private var tripBody: String? = null

    private val scheduler = TestCoroutineScheduler()
    private lateinit var graph: AppGraph
    private lateinit var vm: MainViewModel

    @BeforeEach fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        graph = AppGraph(
            TestPlatform(dir.path.toPath()), ReminderAlarms.None,
            http = HttpClient(
                MockEngine { req ->
                    val path = req.url.encodedPath
                    when {
                        "XML_TRIP_REQUEST2" in path -> tripBody?.let { respond(it, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }
                            ?: respond("boom", HttpStatusCode.InternalServerError)
                        listOf("service-alerts", "trip-updates", "vehicle-positions", "XML_").any { it in path } -> respond("boom", HttpStatusCode.InternalServerError)
                        else -> respond(gtfs, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, gtfs.size.toString()))
                    }
                },
            ),
        )
        runBlocking {
            graph.repository.init()
            graph.store.update(force = true)
        }
        vm = MainViewModel(graph, AppActions.None)
        scheduler.runCurrent()
    }

    @AfterEach fun tearDown() {
        vm.viewModelScope.cancel()
        settle { vm.viewModelScope.coroutineContext.job.isCompleted }
        Dispatchers.resetMain()
    }

    private fun settle(done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (true) {
            scheduler.runCurrent()
            if (done()) return
            check(System.nanoTime() < end) { "timed out" }
            Thread.sleep(5)
        }
    }

    private fun idle() = repeat(40) { scheduler.runCurrent(); Thread.sleep(5) }

    private fun board(at: LocalDateTime, from: Station, to: Station, arriveBy: Boolean = false, live: Boolean = false) {
        vm.pick(PickTarget.TO, to)
        vm.pick(PickTarget.FROM, from)
        vm.setTime(at, arriveBy)
        settle { !vm.state.value.loading && vm.state.value.source == (if (live) Source.LIVE else Source.OFFLINE) }
        idle()
    }

    private fun rows() = vm.state.value.connections.map { it.departure.planned!!.hm() }

    @Test fun liveWalkFromEfaAndOnlyTheBusesThatBeatIt() {
        tripBody = javaClass.getResource("/efa/trip_meran_walk.json")!!.readText()
        board(LocalDateTime(2026, 12, 7, 10, 0), bahnhof, theater, live = true)
        val s = vm.state.value
        val w = assertNotNull(s.walk)
        assertFalse(w.estimated, "EFA's own walk")
        assertEquals(12, w.minutes)
        assertEquals(798, w.meters)
        assertEquals(48, w.path.size)
        assertEquals("10:12", w.arrives!!.hm())
        // 10:07 → 10:10 saves only 2 min, 10:10 → 10:13 none; the walk-only journey is no row.
        assertEquals(listOf("09:56", "10:00", "10:04", "10:05"), rows())
        assertTrue(s.connections.none { c -> c.legs.all { it.mode == Mode.WALK } })
        assertFalse(s.walkOnly)
        assertFalse(s.canLoadLater, "later buses leave later still: they cannot beat walking")
        assertTrue(s.canLoadEarlier)
    }

    @Test fun arriveByWalkSaysWhenToLeave() {
        tripBody = javaClass.getResource("/efa/trip_meran_walk_arr.json")!!.readText()
        board(LocalDateTime(2026, 12, 7, 10, 0), bahnhof, theater, arriveBy = true, live = true)
        val w = assertNotNull(vm.state.value.walk)
        assertEquals("09:48", w.leaves!!.hm())
        // Leaving by bus before 09:51 gains less than 3 min over walking at 09:48.
        assertEquals(listOf("09:55", "09:56"), rows())
        assertTrue(vm.state.value.canLoadLater)
    }

    @Test fun offlineEstimateFromStopPositions() {
        board(LocalDateTime(today, LocalTime(12, 0)), bahnhof, theater)
        val w = assertNotNull(vm.state.value.walk)
        assertTrue(w.estimated)
        assertEquals(12, w.minutes)
        assertEquals("12:12", w.arrives!!.hm())
        assertEquals(listOf("12:00", "12:05"), rows())
    }

    @Test fun farDestinationIsUnchanged() {
        board(LocalDateTime(today, LocalTime(12, 0)), bahnhof, bozen)
        val s = vm.state.value
        assertNull(s.walk)
        assertEquals(listOf("12:00", "12:30", "13:00", "13:30", "14:00"), s.shownConnections.map { it.departure.planned!!.hm() })
        assertTrue(s.canLoadLater)
    }

    @Test fun onlyTheWalkWhenNoBusBeatsIt() {
        board(LocalDateTime(today, LocalTime(12, 0)), u, v) // 100 m: 2 min on foot, the bus takes 2 min too
        val s = vm.state.value
        assertEquals(2, s.walk?.minutes)
        assertEquals(emptyList(), s.connections)
        assertTrue(s.walkOnly)
        assertNull(s.problem)
        assertEquals(emptyList(), s.shownNotices)
    }

    @Test fun departureBoardHasNoWalk() {
        vm.pick(PickTarget.FROM, bahnhof)
        vm.setTime(LocalDateTime(today, LocalTime(12, 0)))
        settle { !vm.state.value.loading && vm.state.value.source != null }
        assertNull(vm.state.value.walk)
        assertTrue(vm.state.value.departures.isNotEmpty())
    }

    @Test fun tappingTheWalkOpensItsDetails() {
        tripBody = javaClass.getResource("/efa/trip_meran_walk.json")!!.readText()
        board(LocalDateTime(2026, 12, 7, 10, 0), bahnhof, theater, live = true)
        vm.showWalk()
        settle { vm.details.value?.loading == false }
        val d = vm.details.value!!
        assertNotNull(d.walk)
        assertEquals(listOf(Mode.WALK), d.legs.map { it.first.mode })
        val map = assertNotNull(rideMap(d))
        assertTrue(map.lines.single().walk)
        assertNull(vm.reminderFor(d), "no reminder for a walk")
    }
}
