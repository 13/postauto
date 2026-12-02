package app.postauto.presentation

import app.postauto.core.minusDays
import app.postauto.core.nowLocal
import app.postauto.data.AppGraph
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.datetime.LocalDate
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import app.postauto.data.Platform
import app.postauto.data.ReminderAlarms
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Location input is plain coordinates (Swift and Android both obtain them natively). */
@OptIn(ExperimentalCoroutinesApi::class)
class LocateTest {
    @TempDir lateinit var dir: File

    private class TestPlatform(root: Path) : Platform {
        private val stores = mutableMapOf<String, Settings>()
        override val dataDir = root / "data"
        override val cacheDir = root / "cache"
        override fun settings(name: String) = stores.getOrPut(name) { MapSettings() }
        override fun language() = "de"
        override fun isOnline() = false
        override fun bundledStations(): BufferedSource = Buffer()
    }

    private lateinit var vm: MainViewModel
    private lateinit var graph: AppGraph

    /** One daily trip from a stop at 46.69/11.17, valid for a year from today. */
    private val feed: ByteArray = run {
        val from = nowLocal().date
        val ymd = { d: LocalDate -> "%04d%02d%02d".format(d.year, d.month.ordinal + 1, d.day) }
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:1:10:0:1,\"Tirolo, Autostazione\",46.69,11.17\nit:1:20:0:1,\"Merano, Stazione\",46.67,11.15",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${ymd(from.minusDays(1))},${ymd(LocalDate(from.year + 1, from.month, 1))}",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\nr,D,t1,Merano",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt1,23:50:00,23:50:00,it:1:10:0:1,1\nt1,24:10:00,24:10:00,it:1:20:0:1,2",
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

    private fun withTimetable() = runBlocking { graph.store.update(force = true) }

    @BeforeEach fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        graph = AppGraph(TestPlatform(dir.path.toPath()), ReminderAlarms.None, http = HttpClient(MockEngine {
            respond(feed, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, feed.size.toString()))
        }))
        runBlocking { graph.repository.init() }
        vm = MainViewModel(graph, AppActions.None)
    }

    /** Work the view model started (e.g. loading departures after a pick) must end before Main is reset. */
    @AfterEach fun tearDown() {
        runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    private fun settled(): NearbyState = runBlocking {
        withTimeout(5_000) { vm.nearby.first { it != NearbyState.Locating } }
    }

    @Test fun secondRequestWhileLocatingIsIgnored() {
        assertTrue(vm.locationRequested())
        assertFalse(vm.locationRequested())
        assertEquals(NearbyState.Locating, vm.nearby.value)
    }

    @Test fun noFixReportsNoLocation() {
        vm.locationRequested()
        vm.locationUnavailable()
        assertEquals(NearbyState.Failed(NearbyState.Reason.NO_LOCATION), settled())
    }

    @Test fun positionWithoutTimetableReportsNoTimetable() {
        vm.locationRequested()
        vm.locate(46.69, 11.17)
        assertEquals(NearbyState.Failed(NearbyState.Reason.NO_TIMETABLE), settled())
    }

    @Test fun deniedAfterRequestIsNotStuck() {
        vm.locationRequested()
        vm.locationDenied()
        assertEquals(NearbyState.Failed(NearbyState.Reason.DENIED), vm.nearby.value)
        assertTrue(vm.locationRequested())
    }

    /** Android regression: the picker started the lookup in its own scope; closing it mid-lookup left "Locating…" forever. */
    @Test fun lookupOutlivesTheScreenThatStartedIt() {
        val fix = CompletableDeferred<Pair<Double, Double>?>()
        val screen = CoroutineScope(UnconfinedTestDispatcher())
        screen.launch { vm.locateWith(null) { fix.await() } }
        assertEquals(NearbyState.Locating, vm.nearby.value)
        screen.cancel() // the user leaves the picker
        fix.complete(46.69 to 11.17)
        assertEquals(NearbyState.Failed(NearbyState.Reason.NO_TIMETABLE), settled())
    }

    @Test fun lookupWithoutFixReportsNoLocation() {
        vm.locateWith(null) { null }
        assertEquals(NearbyState.Failed(NearbyState.Reason.NO_LOCATION), settled())
    }

    /** iOS pickers keep the seconds of "now"; a 07:05:37 query would skip the 07:05 bus in the offline timetable. */
    @Test fun pickedTimeIsWholeMinutes() {
        vm.setTime(kotlinx.datetime.LocalDateTime(2026, 12, 1, 7, 5, 37, 500))
        assertEquals(kotlinx.datetime.LocalDateTime(2026, 12, 1, 7, 5), vm.state.value.time)
    }

    @Test fun nearestStopIsPickedFromHome() {
        withTimetable()
        vm.locateWith(PickTarget.FROM) { 46.69 to 11.17 }
        val from = runBlocking { withTimeout(5_000) { vm.state.first { it.from != null } }.from!! }
        assertTrue(from.id.startsWith("it:1:10"), from.id) // the stop at the fix
        assertEquals(Screen.Home, vm.screen.value)
    }

    /** "Nearest stop" tapped on home, then the user opens the To picker before the fix arrives: stay there. */
    @Test fun lateFixDoesNotPullTheUserOutOfAnotherScreen() {
        withTimetable()
        val fix = CompletableDeferred<Pair<Double, Double>?>()
        vm.locateWith(PickTarget.FROM) { fix.await() }
        vm.open(Screen.Picker(PickTarget.TO))
        fix.complete(46.69 to 11.17)
        assertTrue(settled() is NearbyState.Found)
        Thread.sleep(300) // a wrong pick would follow right after the stops are published
        assertEquals(Screen.Picker(PickTarget.TO), vm.screen.value)
        assertEquals(null, vm.state.value.from)
    }

    @Test fun failingLocationSourceReportsNoLocation() {
        vm.locateWith(null) { throw IOException("location service died") }
        assertEquals(NearbyState.Failed(NearbyState.Reason.NO_LOCATION), settled())
    }
}
