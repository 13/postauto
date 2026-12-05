package app.postauto.presentation

import androidx.lifecycle.viewModelScope
import app.postauto.core.Mode
import app.postauto.core.PlaceKind
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.data.AppGraph
import app.postauto.data.Favorite
import app.postauto.data.Platform
import app.postauto.data.ReminderAlarms
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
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
import kotlinx.datetime.LocalDateTime
import okio.Buffer
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Addresses, places and the current location as From or To: EFA, else the timetable via the nearest stops; no departure board, never saved as a location. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlacesViewModelTest {
    @TempDir lateinit var dir: File

    @Volatile private var online = true

    private inner class TestPlatform(root: Path) : Platform {
        private val stores = mutableMapOf<String, Settings>()
        override val dataDir = root / "data"
        override val cacheDir = root / "cache"
        override fun settings(name: String) = stores.getOrPut(name) { MapSettings() }
        override fun language() = "de"
        override fun isOnline() = online
        override fun bundledStations(): BufferedSource = Buffer()
    }

    /** Parameters of each EFA request (GTFS-RT alert downloads are left out), by endpoint. */
    private val requests = CopyOnWriteArrayList<Pair<String, Parameters>>()
    @Volatile private var tripBody: String? = javaClass.getResource("/efa/trip_address_bozen.json")!!.readText()

    private val scheduler = TestCoroutineScheduler()
    private lateinit var graph: AppGraph
    private lateinit var vm: MainViewModel

    private val address = Station("streetID:7:10:22021051:-1:Rennweg:Meran", "Meran, Rennweg 10", kind = PlaceKind.ADDRESS, lat = 46.671246, lon = 11.159587)
    private val bozen = Station("it:22021:468", "Bozen, Bahnhof")
    private val merano = Station("it:22021:2014", "Meran, Theaterplatz")

    @BeforeEach fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val http = HttpClient(
            MockEngine { req ->
                val endpoint = req.url.encodedPath.substringAfterLast('/')
                if (endpoint.startsWith("XML_")) requests += endpoint to req.url.parameters
                val body = when (endpoint) {
                    "XML_TRIP_REQUEST2" -> tripBody
                    "XML_STOPFINDER_REQUEST" -> javaClass.getResource("/efa/sf_meran_rennweg.json")!!.readText()
                    else -> null
                } ?: return@MockEngine respond("boom", HttpStatusCode.InternalServerError)
                respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            },
        )
        graph = AppGraph(TestPlatform(dir.path.toPath()), ReminderAlarms.None, http = http)
        runBlocking { graph.repository.init() } // no offline timetable at all
        vm = MainViewModel(graph, AppActions.None)
        scheduler.runCurrent()
    }

    @AfterEach fun tearDown() {
        vm.viewModelScope.cancel()
        // IO work resumes on Main: wait for it before Main goes away.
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

    private fun count(endpoint: String) = requests.count { it.first == endpoint }

    private fun loaded() = settle { !vm.state.value.loading }

    @Test fun placeAsFromWithoutToNeedsADestination() {
        vm.pick(PickTarget.FROM, address)
        idle()
        val s = vm.state.value
        assertTrue(s.needsDestination)
        assertFalse(s.loading)
        assertNull(s.problem)
        assertEquals(0, requests.size, "no departure board for a place")
        vm.autoRefresh()
        vm.loadMore()
        vm.loadEarlier()
        idle()
        assertEquals(0, requests.size)
    }

    @Test fun placeConnectionsComeFromEfa() {
        vm.setTime(LocalDateTime(2026, 12, 3, 6, 45))
        vm.pick(PickTarget.TO, bozen)
        vm.pick(PickTarget.FROM, address)
        settle { vm.state.value.source == Source.LIVE && !vm.state.value.loading }
        val s = vm.state.value
        assertFalse(s.needsDestination)
        assertNull(s.problem)
        val c = s.connections.single()
        assertEquals(Mode.WALK, c.legs.first().mode)
        val trip = requests.last { it.first == "XML_TRIP_REQUEST2" }.second
        assertEquals("any", trip["type_origin"])
        assertEquals(address.id, trip["name_origin"])
        // Swapped: the place is the destination, still EFA.
        vm.swap()
        settle { count("XML_TRIP_REQUEST2") == 2 && !vm.state.value.loading }
        assertEquals(address.id, requests.last { it.first == "XML_TRIP_REQUEST2" }.second["name_destination"])
    }

    @Test fun currentLocationIsSentAsCoordinate() {
        vm.setTime(LocalDateTime(2026, 12, 3, 6, 45))
        vm.pick(PickTarget.TO, bozen)
        vm.open(Screen.Picker(PickTarget.FROM))
        assertTrue(vm.hereRequested())
        assertFalse(vm.hereRequested(), "a second tap while locating does nothing")
        vm.hereFound(PickTarget.FROM, 46.6716812, 11.1594609, "Current location")
        assertEquals(Screen.Home, vm.screen.value)
        assertEquals(HereState.IDLE, vm.here.value)
        assertEquals(PlaceKind.LOCATION, vm.state.value.from?.kind)
        assertEquals("Current location", vm.state.value.from?.name)
        settle { count("XML_TRIP_REQUEST2") == 1 && !vm.state.value.loading }
        val trip = requests.last().second
        assertEquals("coord", trip["type_origin"])
        assertEquals("11.15946:46.67168:WGS84[dd.ddddd]", trip["name_origin"])
    }

    @Test fun lateLocationFixDoesNotChangeTheSearch() {
        vm.open(Screen.Picker(PickTarget.FROM))
        assertTrue(vm.hereRequested())
        vm.back()
        vm.hereFound(PickTarget.FROM, 46.67, 11.16, "Current location")
        assertNull(vm.state.value.from)
        vm.hereUnavailable()
        assertEquals(HereState.NO_LOCATION, vm.here.value)
        vm.open(Screen.Picker(PickTarget.TO))
        assertEquals(HereState.IDLE, vm.here.value, "a new picker starts fresh")
    }

    @Test fun offlinePlaceSaysItNeedsInternet() {
        online = false
        vm.pick(PickTarget.TO, bozen)
        vm.pick(PickTarget.FROM, address)
        loaded()
        assertEquals(Problem.NEEDS_INTERNET, vm.state.value.problem)
        assertEquals(0, count("XML_TRIP_REQUEST2"))
        assertTrue(vm.state.value.connections.isEmpty())
    }

    @Test fun efaFailureWithPlaceSaysItNeedsInternet() {
        tripBody = null
        vm.pick(PickTarget.TO, address)
        vm.pick(PickTarget.FROM, merano)
        settle { count("XML_TRIP_REQUEST2") == 1 && !vm.state.value.loading }
        assertEquals(Problem.NEEDS_INTERNET, vm.state.value.problem)
    }

    @Test fun locationCannotBeAFavouriteNorRestored() {
        vm.pick(PickTarget.FROM, merano)
        vm.hereRequested()
        vm.open(Screen.Picker(PickTarget.TO))
        vm.hereFound(PickTarget.TO, 46.5, 11.35, "Current location")
        assertFalse(vm.state.value.canFavorite)
        vm.toggleFavorite()
        assertTrue(vm.favorites.value.isEmpty())
        assertEquals(Favorite(merano, null), graph.prefs.lastSearch, "the location destination is not restored")
        assertTrue(vm.recents.value.none { it.kind == PlaceKind.LOCATION })

        vm.swap() // location is now From
        assertEquals(PlaceKind.LOCATION, vm.state.value.from?.kind)
        assertNull(graph.prefs.lastSearch, "a location start is not restored at all")
    }

    @Test fun addressCanBeAFavouriteAndARecent() {
        vm.pick(PickTarget.FROM, address)
        assertTrue(vm.state.value.canFavorite)
        vm.toggleFavorite()
        assertEquals(listOf(Favorite(address, null)), vm.favorites.value)
        assertEquals(address, vm.recents.value.first())
    }

    @Test fun picksPlacesFromEfaSearch() = runBlocking {
        val found = vm.searchPlaces("Meran Rennweg 10")
        assertEquals(listOf("Meran, Rennweg 10"), found.map { it.name })
        online = false
        assertTrue(vm.searchPlaces("Meran Rennweg 10").isEmpty())
        assertEquals(2, count("XML_STOPFINDER_REQUEST"), "one request per language, none offline")
    }

    /** Shortcuts and notifications open a saved favourite by its ids, places included (they are not in the index). */
    @Test fun openFavoriteByIdsOpensSavedFavourite() {
        graph.prefs.toggleFavorite(address, bozen)
        graph.prefs.toggleFavorite(merano, null, setOf("201|Bozen"))
        vm.open(Screen.Settings)
        assertFalse(vm.openFavoriteByIds(bozen.id, null), "not a favourite")
        assertEquals(Screen.Settings, vm.screen.value)
        assertTrue(vm.openFavoriteByIds(merano.id, null))
        assertEquals(Screen.Home, vm.screen.value)
        assertEquals(merano, vm.state.value.from)
        assertNull(vm.state.value.to)
        assertEquals(setOf("201|Bozen"), vm.state.value.lines)
        assertTrue(vm.openFavoriteByIds(address.id, bozen.id))
        assertEquals(address, vm.state.value.from)
        assertEquals(bozen, vm.state.value.to)
        idle()
    }

    @Test fun moveFavoriteReorders() {
        graph.prefs.toggleFavorite(bozen, null)
        graph.prefs.toggleFavorite(merano, null)
        vm.moveFavorite(1, 0)
        assertEquals(listOf(merano, bozen), vm.favorites.value.map { it.from })
    }
}
