package app.postauto.data

import app.postauto.core.PlaceKind
import app.postauto.core.Station
import com.russhwolf.settings.MapSettings
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class PrefsTest {
    private val a = Station("it:1:10", "Dorf Tirol, Busbahnhof", "Tirolo, Autostazione", "Dorf Tirol")
    private val b = Station("it:1:20", "Meran, Bahnhof")

    @Test fun favoritesRecentsAndLastSearchSurviveRestart() {
        val s = MapSettings()
        Prefs(s).apply {
            toggleFavorite(a, b)
            addRecent(a)
            lastSearch = Favorite(a, null)
            setWifiOnly(false)
        }
        val p = Prefs(s)
        assertEquals(listOf(Favorite(a, b)), p.favorites.value)
        assertEquals(listOf(a), p.recents.value)
        assertEquals(Favorite(a, null), p.lastSearch)
        assertFalse(p.wifiOnly.value)
        assertTrue(p.isFavorite(a, b))
    }

    /** Values written by version 0.2 (SharedPreferences "postauto") are read unchanged. */
    @Test fun readsExistingStoredFormat() {
        val s = MapSettings(
            "favorites" to """[{"from":{"id":"it:1:10","name":"Dorf Tirol, Busbahnhof","alt":"Tirolo, Autostazione","loc":"Dorf Tirol"},"to":null}]""",
            "recents" to """[{"id":"it:1:20","name":"Meran, Bahnhof","alt":"","loc":""}]""",
        )
        val p = Prefs(s)
        assertEquals(listOf(Favorite(a, null)), p.favorites.value)
        assertTrue(p.favorites.value.single().lines.isEmpty(), "no stored filter: all lines")
        assertEquals(listOf(b), p.recents.value)
        assertTrue(p.wifiOnly.value, "default: Wi-Fi only")
    }

    @Test fun lineFilterSurvivesRestartAndKeepsIdentity() {
        val s = MapSettings()
        Prefs(s).apply {
            toggleFavorite(a, null, setOf("201|Meran"))
            toggleFavorite(b, null)
            setFavoriteLines(b, null, setOf("10A|Bozen", "14|Bozen"))
            setFavoriteLines(a, b, setOf("x|y")) // not a favourite: nothing
            lastSearch = Favorite(b, null, setOf("14|Bozen"))
        }
        val p = Prefs(s)
        assertEquals(listOf(Favorite(a, null, setOf("201|Meran")), Favorite(b, null, setOf("10A|Bozen", "14|Bozen"))), p.favorites.value)
        assertEquals(setOf("14|Bozen"), p.lastSearch?.lines)
        assertTrue(p.isFavorite(a, null))
        assertEquals(setOf("201|Meran"), p.favorite(a, null)?.lines)
        // Unfiltered: stored as before; toggling removes regardless of the filter.
        p.setFavoriteLines(a, null, emptySet())
        assertFalse(s.getString("favorites", "").substringBefore("it:1:20").contains("lines"))
        p.toggleFavorite(b, null)
        assertEquals(listOf(a.id), Prefs(s).favorites.value.map { it.from.id })
    }

    @Test fun renameKeepsLineFilter() {
        val p = Prefs(MapSettings()).apply {
            toggleFavorite(a, null, setOf("201|Meran"))
            lastSearch = Favorite(a, null, setOf("201|Meran"))
        }
        p.renameStations { Station(it, "Neu") }
        assertEquals(setOf("201|Meran"), p.favorites.value.single().lines)
        assertEquals(setOf("201|Meran"), p.lastSearch?.lines)
    }

    @Test fun unreadableLineFilterMeansAllLines() {
        val p = Prefs(MapSettings("favorites" to """[{"from":{"id":"a","name":"A"},"to":null,"lines":"201"},{"from":{"id":"b","name":"B"},"lines":["1|X",3,null]}]"""))
        assertEquals(listOf(emptySet(), setOf("1|X", "3")), p.favorites.value.map { it.lines })
    }

    @Test fun oneBrokenFavoriteKeepsTheRest() {
        val s = MapSettings("favorites" to """[{"from":{"id":"a","name":"A"}},{"from":{}},42]""")
        val p = Prefs(s)
        assertEquals(listOf("a"), p.favorites.value.map { it.from.id })
        p.toggleFavorite(b, null)
        assertTrue(s.getString("favorites", "").contains("\"a\""))
    }

    @Test fun oneBrokenRecentKeepsTheRest() {
        val s = MapSettings("recents" to """[{"id":"a","name":"A"},{"name":"no id"},42]""")
        val p = Prefs(s)
        assertEquals(listOf("a"), p.recents.value.map { it.id })
        p.addRecent(b)
        assertTrue(s.getString("recents", "").contains("\"a\""))
    }

    @Test fun settingsSurviveRestartWithDefaults() {
        val s = MapSettings()
        Prefs(s).apply {
            assertEquals(ThemeMode.SYSTEM, theme.value)
            assertTrue(dynamicColor.value)
            assertEquals(StopNames.AUTO, stopNames.value)
            assertEquals(5, reminderLead.value)
            setTheme(ThemeMode.DARK)
            setDynamicColor(false)
            setStopNames(StopNames.ITALIAN)
            setReminderLead(10)
        }
        val p = Prefs(s)
        assertEquals(ThemeMode.DARK, p.theme.value)
        assertFalse(p.dynamicColor.value)
        assertEquals(StopNames.ITALIAN, p.stopNames.value)
        assertEquals(10, p.reminderLead.value)
    }

    @Test fun unknownStoredValuesFallBackToDefaults() {
        val p = Prefs(MapSettings("theme" to "PURPLE", "stop_names" to "", "reminder_lead" to 7))
        assertEquals(ThemeMode.SYSTEM, p.theme.value)
        assertEquals(StopNames.AUTO, p.stopNames.value)
        assertEquals(5, p.reminderLead.value)
    }

    @Test fun stopNameLanguage() {
        val p = Prefs(MapSettings())
        assertEquals("de", p.stopNameLanguage("de"))
        assertEquals("de", p.stopNameLanguage("en"))
        assertEquals("it", p.stopNameLanguage("it"))
        p.setStopNames(StopNames.GERMAN)
        assertEquals("de", p.stopNameLanguage("it"))
        p.setStopNames(StopNames.ITALIAN)
        assertEquals("it", p.stopNameLanguage("en"))
    }

    @Test fun renameStationsUpdatesSavedNames() {
        val s = MapSettings()
        val p = Prefs(s).apply {
            toggleFavorite(a, b)
            addRecent(b)
            lastSearch = Favorite(a, b)
        }
        val italian = mapOf(a.id to Station(a.id, "Tirolo, Autostazione", "Dorf Tirol, Busbahnhof"), b.id to Station(b.id, "Merano, Stazione"))
        p.renameStations { italian[it] }
        assertEquals("Tirolo, Autostazione", p.favorites.value.single().from.name)
        assertEquals("Merano, Stazione", p.favorites.value.single().to?.name)
        assertEquals("Merano, Stazione", Prefs(s).recents.value.single().name)
        assertEquals("Merano, Stazione", Prefs(s).lastSearch?.to?.name)
    }

    @Test fun clearRecents() {
        val s = MapSettings()
        Prefs(s).apply { addRecent(a); clearRecents() }
        assertTrue(Prefs(s).recents.value.isEmpty())
    }

    private val address = Station("streetID:7:10:22021051", "Meran, Rennweg 10", locality = "Meran", kind = PlaceKind.ADDRESS, lat = 46.671246, lon = 11.159587)
    private val here = Station.here(46.67, 11.16, "Current location")

    @Test fun placesSurviveRestartWithKindAndCoordinates() {
        val s = MapSettings()
        Prefs(s).apply {
            toggleFavorite(address, b)
            toggleFavorite(a, address)
            addRecent(address)
            lastSearch = Favorite(address, b)
        }
        val p = Prefs(s)
        assertEquals(listOf(Favorite(address, b), Favorite(a, address)), p.favorites.value)
        assertEquals(PlaceKind.ADDRESS, p.favorites.value.first().from.kind)
        assertEquals(11.159587, p.favorites.value.first().from.lon)
        assertEquals(listOf(address), p.recents.value)
        assertEquals(Favorite(address, b), p.lastSearch)
        // A stop is still stored exactly as before places existed.
        val stops = MapSettings().also { Prefs(it).toggleFavorite(a, b) }
        assertEquals(
            """[{"from":{"id":"it:1:10","name":"Dorf Tirol, Busbahnhof","alt":"Tirolo, Autostazione","loc":"Dorf Tirol"},"to":{"id":"it:1:20","name":"Meran, Bahnhof","alt":"","loc":""}}]""",
            stops.getString("favorites", ""),
        )
    }

    @Test fun currentLocationIsNeverStored() {
        val s = MapSettings()
        val p = Prefs(s)
        p.toggleFavorite(here, null)
        p.toggleFavorite(a, here)
        assertTrue(p.favorites.value.isEmpty())
        assertFalse(p.canFavorite(a, here))
        assertTrue(p.canFavorite(address, a))
        p.addRecent(here)
        assertTrue(p.recents.value.isEmpty())
        p.lastSearch = Favorite(a, here, setOf("1|X"))
        assertEquals(Favorite(a, null), Prefs(s).lastSearch, "a location destination is dropped")
        p.lastSearch = Favorite(here, b)
        assertEquals(null, Prefs(s).lastSearch, "a location start drops the search")
    }

    @Test fun unknownPlaceKindIsStillAPlace() {
        val p = Prefs(MapSettings("favorites" to """[{"from":{"id":"x:1","name":"X","kind":"MOUNTAIN"},"to":null},{"from":{"id":"coord:1","name":"Here","kind":"LOCATION"},"to":null}]"""))
        assertEquals(listOf(PlaceKind.ADDRESS), p.favorites.value.map { it.from.kind })
    }

    @Test fun renameLeavesPlacesAlone() {
        val p = Prefs(MapSettings()).apply { toggleFavorite(address, a) }
        p.renameStations { Station(it, "Neu") }
        assertEquals("Meran, Rennweg 10", p.favorites.value.single().from.name)
        assertEquals("Neu", p.favorites.value.single().to?.name)
    }

    @Test fun widgetOnlyForStops() {
        assertTrue(Favorite(a, b).fitsWidget)
        assertFalse(Favorite(address, b).fitsWidget)
        assertFalse(Favorite(a, address).fitsWidget)
    }

    @Test fun moveFavoriteReordersAndSurvivesRestart() {
        val s = MapSettings()
        val c = Station("it:1:30", "Algund")
        Prefs(s).apply {
            toggleFavorite(a, null)
            toggleFavorite(b, null)
            toggleFavorite(a, b, setOf("x|y"))
            toggleFavorite(c, null)
            moveFavorite(3, 0) // c to the top
            moveFavorite(1, 2) // a down one
        }
        val p = Prefs(s)
        assertEquals(listOf(Favorite(c, null), Favorite(b, null), Favorite(a, null), Favorite(a, b, setOf("x|y"))), p.favorites.value)
        val before = p.favorites.value
        p.moveFavorite(0, 4)
        p.moveFavorite(-1, 0)
        p.moveFavorite(2, 2)
        assertEquals(before, p.favorites.value, "out of range or same place: unchanged")
        p.moveFavorite(0, 3) // to the end
        assertEquals(listOf(b, a, a, c), p.favorites.value.map { it.from })
    }

    @Test fun favoriteByIds() {
        val p = Prefs(MapSettings())
        p.toggleFavorite(a, b)
        p.toggleFavorite(a, null)
        assertEquals(Favorite(a, b), p.favoriteByIds(a.id, b.id))
        assertEquals(Favorite(a, null), p.favoriteByIds(a.id, null))
        assertEquals(null, p.favoriteByIds(b.id, null))
    }
}
