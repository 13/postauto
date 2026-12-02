package app.postauto.presentation

import app.postauto.data.AppGraph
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

    @BeforeEach fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val graph = AppGraph(TestPlatform(dir.path.toPath()), ReminderAlarms.None)
        runBlocking { graph.repository.init() }
        vm = MainViewModel(graph, AppActions.None)
    }

    @AfterEach fun tearDown() = Dispatchers.resetMain()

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
}
