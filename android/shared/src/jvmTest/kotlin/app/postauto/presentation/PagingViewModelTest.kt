package app.postauto.presentation

import androidx.lifecycle.viewModelScope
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

/**
 * "Earlier"/"Later" add exactly three rows and a new board shows five, on the offline timetable (live data fails):
 * line 1 every 10 min from 06:00 to 21:50 and line 2 hourly at :05, from S to T.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PagingViewModelTest {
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

    private val gtfs: ByteArray = run {
        val trips = StringBuilder("route_id,service_id,trip_id,trip_headsign\n")
        val times = StringBuilder("trip_id,arrival_time,departure_time,stop_id,stop_sequence\n")
        fun trip(route: String, id: String, minute: Int, from: String = "it:9:1:0:1") {
            trips.append("$route,D,$id,T\n")
            val a = "%02d:%02d:00".format(minute / 60, minute % 60)
            val b = "%02d:%02d:00".format((minute + 10) / 60, (minute + 10) % 60)
            times.append("$id,$a,$a,$from,1\n$id,$b,$b,it:9:2:0:1,2\n")
        }
        (6 * 60 until 22 * 60 step 10).forEach { trip("r1", "a$it", it) }
        (6 * 60 + 5 until 22 * 60 step 60).forEach { trip("r2", "b$it", it) }
        // Line 3 from U: around the clock, for a board at "now" whatever the time the test runs.
        (0 until 24 * 60 step 5).forEach { trip("r3", "c$it", it, from = "it:9:3:0:1") }
        // Line 221 from V to W as reported: the day starts at 06:34 and ends at 20:47.
        (listOf(6 * 60 + 34) + (7 * 60 + 15..19 * 60 + 45 step 30) + listOf(20 * 60 + 17, 20 * 60 + 47)).forEach {
            trips.append("r4,D,d$it,W\n")
            val a = "%02d:%02d:00".format(it / 60, it % 60)
            val b = "%02d:%02d:00".format((it + 10) / 60, (it + 10) % 60)
            times.append("d$it,$a,$a,it:9:4:0:1,1\nd$it,$b,$b,it:9:5:0:1,2\n")
        }
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:9:1:0:1,S,46.1,11.1\nit:9:2:0:1,T,46.2,11.2\nit:9:3:0:1,U,46.3,11.3\n" +
                "it:9:4:0:1,V,46.4,11.4\nit:9:5:0:1,W,46.5,11.5",
            "routes.txt" to "route_id,route_short_name,route_type\nr1,1,3\nr2,2,3\nr3,3,3\nr4,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${today.minusDays(1).basicIso()},${LocalDate(today.year + 1, today.month, 1).basicIso()}",
            "trips.txt" to trips.toString().trim(),
            "stop_times.txt" to times.toString().trim(),
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

    private val scheduler = TestCoroutineScheduler()
    private lateinit var graph: AppGraph
    private lateinit var vm: MainViewModel

    @BeforeEach fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        // Every realtime and EFA request fails: the timetable is shown.
        graph = AppGraph(
            TestPlatform(dir.path.toPath()), ReminderAlarms.None,
            http = HttpClient(
                MockEngine { req ->
                    if (listOf("service-alerts", "trip-updates", "vehicle-positions", "XML_").any { it in req.url.encodedPath }) {
                        respond("boom", HttpStatusCode.InternalServerError)
                    } else {
                        respond(gtfs, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, gtfs.size.toString()))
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

    private fun shown() = vm.state.value.shownDepartures.map { it.line + "@" + it.planned.hm() }

    private fun board(h: Int, m: Int, to: Station? = null, from: Station = Station("it:9:1", "S")) {
        vm.setTime(LocalDateTime(today, LocalTime(h, m)))
        if (to != null) vm.pick(PickTarget.TO, to)
        vm.pick(PickTarget.FROM, from)
        settle { !vm.state.value.loading && vm.state.value.source != null }
        idle()
    }

    private fun tapLater() {
        vm.loadMore()
        settle { !vm.state.value.loadingMore }
        idle()
    }

    private fun tapEarlier() {
        vm.loadEarlier()
        settle { !vm.state.value.loadingEarlier }
        idle()
    }

    @Test fun departuresStartWithFiveAndPageByThree() {
        board(12, 0)
        assertEquals(Source.OFFLINE, vm.state.value.source)
        assertEquals(listOf("1@12:00", "2@12:05", "1@12:10", "1@12:20", "1@12:30"), shown())
        tapLater()
        assertEquals(listOf("1@12:00", "2@12:05", "1@12:10", "1@12:20", "1@12:30", "1@12:40", "1@12:50", "1@13:00"), shown())
        tapEarlier()
        assertEquals(listOf("1@11:30", "1@11:40", "1@11:50", "1@12:00"), shown().take(4))
        assertEquals(11, shown().size)
        tapEarlier() // from the rows already loaded by the first tap
        assertEquals(14, shown().size)
        assertEquals("2@11:05", shown().first())
    }

    @Test fun laterCountsRowsAfterTheFilter() {
        board(12, 0)
        vm.toggleLine(lineKey("2", "T"))
        // Line 2 runs hourly: the first page (40 rows, 12:00 … about 17:30) has only six of them.
        assertEquals(listOf("2@12:05", "2@13:05", "2@14:05", "2@15:05", "2@16:05"), shown())
        tapLater() // needs a fetch for the third one
        assertEquals(listOf("2@17:05", "2@18:05", "2@19:05"), shown().drop(5))
        tapEarlier()
        assertEquals(listOf("2@09:05", "2@10:05", "2@11:05"), shown().take(3))
    }

    @Test fun laterGoesOnIntoTheNextDay() {
        board(21, 10)
        assertEquals(listOf("1@21:10", "1@21:20", "1@21:30", "1@21:40", "1@21:50"), shown())
        tapLater() // the board goes on with the next morning
        assertEquals(listOf("1@06:00", "2@06:05", "1@06:10"), shown().drop(5))
    }

    /** "Yesterday 20:47" as "-1@20:47", today's as "0@…". */
    private fun day(t: LocalDateTime) = "${t.date.toEpochDays() - today.toEpochDays()}@${t.hm()}"

    private val v = Station("it:9:4", "V")

    @Test fun earlierDeparturesPageByDay() {
        board(7, 7, from = v)
        assertEquals(listOf("0@07:15", "0@07:45", "0@08:15", "0@08:45", "0@09:15"), vm.state.value.shownDepartures.map { day(it.planned) })
        tapEarlier() // today has only 06:34 before: just that one
        assertEquals(listOf("0@06:34", "0@07:15"), vm.state.value.shownDepartures.take(2).map { day(it.planned) })
        assertEquals(6, vm.state.value.shownDepartures.size)
        tapEarlier() // then the last three of yesterday
        assertEquals(listOf("-1@19:45", "-1@20:17", "-1@20:47", "0@06:34"), vm.state.value.shownDepartures.take(4).map { day(it.planned) })
        tapEarlier() // and on back through yesterday
        assertEquals(listOf("-1@18:15", "-1@18:45", "-1@19:15", "-1@19:45"), vm.state.value.shownDepartures.take(4).map { day(it.planned) })
        assertEquals(12, vm.state.value.shownDepartures.size)
    }

    @Test fun earlierConnectionsPageByDay() {
        board(7, 7, to = Station("it:9:5", "W"), from = v)
        fun shownC() = vm.state.value.shownConnections.map { day(it.departure.planned!!) }
        assertEquals(listOf("0@07:15", "0@07:45", "0@08:15", "0@08:45", "0@09:15"), shownC())
        tapEarlier()
        assertEquals(listOf("0@06:34", "0@07:15"), shownC().take(2))
        assertEquals(6, shownC().size)
        tapEarlier()
        assertEquals(listOf("-1@19:45", "-1@20:17", "-1@20:47", "0@06:34"), shownC().take(4))
        tapEarlier()
        assertEquals(listOf("-1@18:15", "-1@18:45", "-1@19:15", "-1@19:45"), shownC().take(4))
        assertEquals(12, shownC().size)
    }

    @Test fun laterStaysInTodayUntilItsLastRow() {
        board(19, 0, from = v) // 19:15, 19:45, 20:17, 20:47, then tomorrow 06:34
        assertEquals(listOf("0@19:15", "0@19:45", "0@20:17", "0@20:47", "1@06:34"), vm.state.value.shownDepartures.map { day(it.planned) })
        tapLater() // today is over: the next three come from tomorrow
        assertEquals(listOf("1@07:15", "1@07:45", "1@08:15"), vm.state.value.shownDepartures.drop(5).map { day(it.planned) })
        board(18, 30, from = v) // 18:45 … 20:47 and 06:34 tomorrow
        assertEquals(listOf("0@18:45", "0@19:15", "0@19:45", "0@20:17", "0@20:47"), vm.state.value.shownDepartures.map { day(it.planned) })
        tapLater()
        assertEquals(listOf("1@06:34", "1@07:15", "1@07:45"), vm.state.value.shownDepartures.drop(5).map { day(it.planned) })
        board(18, 0, from = v) // 18:15 … 20:17: today's 20:47 is left, so that one alone
        tapLater()
        assertEquals(listOf("0@20:47"), vm.state.value.shownDepartures.drop(5).map { day(it.planned) })
        tapLater()
        assertEquals(listOf("1@06:34", "1@07:15", "1@07:45"), vm.state.value.shownDepartures.drop(6).map { day(it.planned) })
    }

    @Test fun newSearchResetsToFive() {
        board(12, 0)
        tapLater()
        tapLater()
        assertEquals(11, shown().size)
        vm.setTime(LocalDateTime(today, LocalTime(14, 0)))
        settle { !vm.state.value.loading && vm.state.value.source != null }
        assertEquals(5, shown().size)
        assertEquals("1@14:00", shown().first())
    }

    @Test fun connectionsStartWithFiveAndPageByThree() {
        board(12, 0, to = Station("it:9:2", "T"))
        val c = vm.state.value.shownConnections
        assertEquals(listOf("12:00", "12:05", "12:10", "12:20", "12:30"), c.map { it.departure.planned!!.hm() })
        tapLater()
        assertEquals(8, vm.state.value.shownConnections.size)
        tapEarlier()
        val after = vm.state.value.shownConnections.map { it.departure.planned!!.hm() }
        assertEquals(11, after.size)
        assertEquals(listOf("11:30", "11:40", "11:50", "12:00"), after.take(4))
    }

    @Test fun autoRefreshKeepsTheCount() {
        vm.pick(PickTarget.FROM, Station("it:9:3", "U")) // now
        settle { !vm.state.value.loading && vm.state.value.source != null }
        idle()
        assertEquals(5, shown().size)
        tapLater()
        tapLater()
        assertEquals(11, shown().size)
        vm.autoRefresh()
        settle { !vm.state.value.loading }
        idle()
        assertEquals(11, shown().size)
        vm.refresh() // pulled to refresh: a new board
        settle { !vm.state.value.loading }
        idle()
        assertEquals(5, shown().size)
    }

    @Test fun departuresFromAStopOfTheMap() {
        board(12, 0, to = Station("it:9:2", "T"))
        vm.departuresFrom("it:9:3")
        settle { !vm.state.value.loading && vm.state.value.source != null }
        val s = vm.state.value
        assertEquals("it:9:3", s.from?.id)
        assertEquals(null, s.to)
        assertEquals(null, s.time)
        assertEquals(null, vm.details.value)
        vm.departuresFrom("it:9:unknown") // not a stop of the app: nothing happens
        assertEquals("it:9:3", vm.state.value.from?.id)
    }
}
