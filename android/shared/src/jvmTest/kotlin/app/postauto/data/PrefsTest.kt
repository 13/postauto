package app.postauto.data

import app.postauto.core.Station
import com.russhwolf.settings.MapSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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
        assertEquals(listOf(b), p.recents.value)
        assertTrue(p.wifiOnly.value, "default: Wi-Fi only")
    }
}
