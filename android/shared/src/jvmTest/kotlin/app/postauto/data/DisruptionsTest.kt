package app.postauto.data

import app.postauto.core.Alert
import app.postauto.core.PlaceKind
import app.postauto.core.Station
import app.postauto.core.minusDays
import app.postauto.core.minusMinutes
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import org.junit.jupiter.api.io.TempDir
import com.russhwolf.settings.Settings
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import com.russhwolf.settings.MapSettings
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which service alerts the background check notifies, and how notified ids are kept. */
class DisruptionsTest {
    private val now = LocalDateTime(2026, 12, 4, 10, 0)

    private val meran = Station("it:22021:10", "Meran, Bahnhof")
    private val tirol = Station("it:22021:20", "Dorf Tirol")
    private val bozen = Station("it:22021:30", "Bozen, Bahnhof")
    private val address = Station("streetID:123", "Laubengasse 1", kind = PlaceKind.ADDRESS)

    private val routeLines = mapOf("r221" to "221", "r211" to "211", "r10A" to "10A")

    private fun alert(
        id: String,
        stops: Set<String> = emptySet(),
        routes: Set<String> = emptySet(),
        periods: List<Pair<LocalDateTime?, LocalDateTime?>> = emptyList(),
    ) = Alert(id, periods, stops, routes, "DETOUR", mapOf("de" to "Titel $id"), mapOf("de" to "Text $id"))

    private fun ids(
        alerts: List<Alert>,
        favorites: List<Favorite>,
        notified: Set<String> = emptySet(),
        at: LocalDateTime = now,
    ) = disruptionsToNotify(alerts, favorites, notified, at, routeLines).map { it.alert.id }

    // ---------------------------------------------------------------- matching

    @Test fun stopAlertAtFavouriteStation() {
        val a = alert("a", stops = setOf("it:22021:10:1:1564"))
        assertEquals(listOf("a"), ids(listOf(a), listOf(Favorite(meran, null))))
    }

    @Test fun parentStationIdMatches() {
        val a = alert("a", stops = setOf("Parentit:22021:10"))
        assertEquals(listOf("a"), ids(listOf(a), listOf(Favorite(meran, null))))
    }

    @Test fun stopAlertAtDestinationStation() {
        val a = alert("a", stops = setOf("it:22021:20:0:1"))
        assertEquals(listOf("a"), ids(listOf(a), listOf(Favorite(meran, tirol))))
    }

    @Test fun otherStationDoesNotMatch() {
        // it:22021:100 starts with it:22021:10 but is another station.
        val a = alert("a", stops = setOf("it:22021:100:0:1", "it:22021:30:0:1"))
        assertEquals(emptyList(), ids(listOf(a), listOf(Favorite(meran, tirol))))
    }

    @Test fun routeAlertForFilteredLine() {
        val a = alert("a", routes = setOf("r221"))
        val f = Favorite(meran, null, lines = setOf("221|Dorf Tirol", "211|Schenna"))
        assertEquals(listOf("a"), ids(listOf(a), listOf(f)))
    }

    @Test fun routeAlertForOtherLineDoesNotMatch() {
        val a = alert("a", routes = setOf("r10A"))
        val f = Favorite(meran, null, lines = setOf("221|Dorf Tirol"))
        assertEquals(emptyList(), ids(listOf(a), listOf(f)))
    }

    @Test fun lineNameComparedWholeNotAsPrefix() {
        val a = alert("a", routes = setOf("r10A"))
        val f = Favorite(meran, null, lines = setOf("10|Bozen"))
        assertEquals(emptyList(), ids(listOf(a), listOf(f)))
    }

    @Test fun routeAlertIgnoredWithoutLineFilter() {
        val a = alert("a", routes = setOf("r221"))
        assertEquals(emptyList(), ids(listOf(a), listOf(Favorite(meran, tirol))))
    }

    @Test fun unknownRouteDoesNotMatch() {
        val a = alert("a", routes = setOf("r999"))
        val f = Favorite(meran, null, lines = setOf("221|Dorf Tirol"))
        assertEquals(emptyList(), ids(listOf(a), listOf(f)))
    }

    @Test fun placesMatchNothingButTheirStopEndDoes() {
        val atAddress = alert("addr", stops = setOf("streetID:123"))
        val atStop = alert("stop", stops = setOf("it:22021:30:0:1"))
        assertEquals(listOf("stop"), ids(listOf(atAddress, atStop), listOf(Favorite(address, bozen))))
    }

    @Test fun noFavouritesNothing() {
        assertEquals(emptyList(), ids(listOf(alert("a", stops = setOf("it:22021:10:0:1"))), emptyList()))
    }

    // ---------------------------------------------------------------- active periods

    @Test fun alertWithoutPeriodsIsActive() {
        assertEquals(listOf("a"), ids(listOf(alert("a", stops = setOf("it:22021:10:0:1"))), listOf(Favorite(meran, null))))
    }

    @Test fun expiredAlertSkipped() {
        val a = alert("a", stops = setOf("it:22021:10:0:1"), periods = listOf(now.copyHour(6) to now.copyHour(9)))
        assertEquals(emptyList(), ids(listOf(a), listOf(Favorite(meran, null))))
    }

    @Test fun futureAlertWaitsUntilItStarts() {
        val a = alert("a", stops = setOf("it:22021:10:0:1"), periods = listOf(now.copyHour(14) to null))
        val favs = listOf(Favorite(meran, null))
        assertEquals(emptyList(), ids(listOf(a), favs))
        assertEquals(listOf("a"), ids(listOf(a), favs, at = now.copyHour(15)))
    }

    @Test fun anyActivePeriodCounts() {
        val a = alert(
            "a",
            stops = setOf("it:22021:10:0:1"),
            periods = listOf(now.copyHour(6) to now.copyHour(7), now.copyHour(9) to now.copyHour(11)),
        )
        assertEquals(listOf("a"), ids(listOf(a), listOf(Favorite(meran, null))))
    }

    // ---------------------------------------------------------------- dedupe

    @Test fun alreadyNotifiedSkipped() {
        val a = alert("a", stops = setOf("it:22021:10:0:1"))
        val b = alert("b", stops = setOf("it:22021:10:0:2"))
        assertEquals(listOf("b"), ids(listOf(a, b), listOf(Favorite(meran, null)), notified = setOf("a")))
    }

    @Test fun oneHitPerAlertWithFirstMatchingFavourite() {
        val a = alert("a", stops = setOf("it:22021:10:0:1", "it:22021:20:0:1"))
        val f1 = Favorite(tirol, null)
        val f2 = Favorite(meran, tirol)
        val hits = disruptionsToNotify(listOf(a, a), listOf(f1, f2), emptySet(), now, routeLines)
        assertEquals(1, hits.size)
        assertEquals(f1, hits.single().favorite)
    }

    @Test fun pruneKeepsCurrentAndRecentDropsOld() {
        val kept = pruneNotified(
            mapOf(
                "current-old" to now.minusDaysTest(60),
                "gone-recent" to now.minusDaysTest(3),
                "gone-old" to now.minusDaysTest(NOTIFIED_KEEP_DAYS + 1),
            ),
            current = setOf("current-old"),
            now = now,
        )
        assertEquals(setOf("current-old", "gone-recent"), kept.keys)
    }

    @Test fun pruneCapsSizeKeepingNewest() {
        val many = (0 until NOTIFIED_MAX + 50).associate { "id$it" to now.minusMinutesTest(it.toLong()) }
        val kept = pruneNotified(many, current = many.keys, now = now)
        assertEquals(NOTIFIED_MAX, kept.size)
        assertTrue("id0" in kept)
        assertFalse("id${NOTIFIED_MAX + 49}" in kept)
    }

    // ---------------------------------------------------------------- the check itself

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

    @Test fun checkWithoutMatchableFavoritesDoesNotFetch() = runBlocking {
        val alertFetches = AtomicInteger()
        val http = HttpClient(MockEngine {
            if (it.url.encodedPath.endsWith("service-alerts")) alertFetches.incrementAndGet()
            respond("{\"entity\":[]}")
        })
        val graph = AppGraph(TestPlatform(dir.path.toPath()), ReminderAlarms.None, http = http)
        graph.prefs.setDisruptionAlerts(true)
        graph.prefs.toggleFavorite(address, null)
        assertEquals(emptyList(), graph.disruptions.check())
        assertEquals(0, alertFetches.get(), "an address favourite can match no alert")
        graph.prefs.toggleFavorite(meran, null)
        graph.disruptions.check()
        assertEquals(1, alertFetches.get(), "a stop favourite needs the alerts")
    }

    // ---------------------------------------------------------------- stored state

    @Test fun settingAndNotifiedIdsSurviveRestart() {
        val s = MapSettings()
        Prefs(s).apply {
            assertFalse(disruptionAlerts.value, "off by default")
            setDisruptionAlerts(true)
            notifiedAlerts = mapOf("a" to now, "b:with:colons" to now.copyHour(8))
        }
        val p = Prefs(s)
        assertTrue(p.disruptionAlerts.value)
        assertEquals(mapOf("a" to now, "b:with:colons" to now.copyHour(8)), p.notifiedAlerts)
        p.notifiedAlerts = emptyMap()
        assertEquals(emptyMap(), Prefs(s).notifiedAlerts)
    }

    @Test fun unreadableNotifiedIdsAreEmpty() {
        assertEquals(emptyMap(), Prefs(MapSettings("notified_alerts" to "nonsense")).notifiedAlerts)
        assertEquals(mapOf("ok" to now), Prefs(MapSettings("notified_alerts" to """{"bad":"x","ok":"$now","n":1}""")).notifiedAlerts)
    }

    private fun LocalDateTime.copyHour(h: Int) = LocalDateTime(date, kotlinx.datetime.LocalTime(h, 0))
    private fun LocalDateTime.minusDaysTest(n: Long) = LocalDateTime(date.minusDays(n), time)
    private fun LocalDateTime.minusMinutesTest(n: Long) = minusMinutes(n)
}
