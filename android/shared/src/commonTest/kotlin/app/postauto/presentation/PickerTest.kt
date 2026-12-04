package app.postauto.presentation

import app.postauto.core.PlaceKind
import app.postauto.core.Station
import app.postauto.core.plusMinutes
import app.postauto.data.Favorite
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PickerTest {
    private val meran = Station("it:1:1", "Meran, Bahnhof")
    private val bozen = Station("it:1:2", "Bozen, Bahnhof")
    private val tirol = Station("it:1:3", "Dorf Tirol")
    private val lana = Station("it:1:4", "Lana")
    private val address = Station("addr:9", "Lauben 1", kind = PlaceKind.ADDRESS)

    private val favorites = listOf(Favorite(meran, bozen), Favorite(tirol, null))
    private val recents = listOf(bozen, address, meran, lana)
    private val nearby = NearbyState.Found(listOf(meran to 120, tirol to 900, lana to 1500))

    @Test fun pickingToHidesFromEverywhereAndNearbyBlock() {
        val p = pickerSuggestions(PickTarget.TO, meran, null, favorites, recents, nearby)
        assertFalse(p.here, "no current location as destination")
        assertFalse(p.nearby, "no nearby block for the destination")
        assertNull(p.nearbyStops)
        assertEquals(listOf(bozen, tirol), p.favorites)
        assertEquals(listOf(bozen, address, lana), p.recents)
    }

    @Test fun pickingFromHidesToAndOwnValueFromRecentsAndNearby() {
        val p = pickerSuggestions(PickTarget.FROM, meran, bozen, favorites, recents, nearby)
        assertTrue(p.here)
        assertTrue(p.nearby)
        // Bozen (To) never; Meran (From itself) not among recents/nearby, but kept as a favourite.
        assertEquals(listOf(meran, tirol), p.favorites)
        assertEquals(listOf(address, lana), p.recents)
        assertEquals(listOf(NearbyStop(tirol, 900, 15), NearbyStop(lana, 1500, 25)), p.nearbyStops)
    }

    @Test fun placesCompareById() {
        val p = pickerSuggestions(PickTarget.FROM, null, address.copy(name = "renamed"), favorites, recents, nearby)
        assertEquals(listOf(bozen, meran, lana), p.recents)
    }

    @Test fun nearbyWithoutResultIsNull() {
        val p = pickerSuggestions(PickTarget.FROM, null, null, emptyList(), emptyList(), NearbyState.Locating)
        assertTrue(p.nearby)
        assertNull(p.nearbyStops)
    }

    @Test fun nearbyShowsAtMostFive() {
        val many = NearbyState.Found((1..8).map { Station("s$it", "S$it") to it * 100 })
        assertEquals(NEARBY_SHOWN, pickerSuggestions(PickTarget.FROM, null, null, emptyList(), emptyList(), many).nearbyStops?.size)
    }

    @Test fun searchResultsDropOtherField() {
        assertEquals(listOf(meran, lana), withoutOtherField(listOf(meran, bozen, lana), PickTarget.FROM, null, bozen))
        assertEquals(listOf(bozen, lana), withoutOtherField(listOf(meran, bozen, lana), PickTarget.TO, meran, null))
        assertEquals(listOf(meran, lana), withoutOtherField(listOf(meran, lana), PickTarget.FROM, null, null))
    }

    @Test fun walkMinutesEstimate() {
        // × 1.3 at 80 m/min, rounded up, at least 1.
        assertEquals(1, walkMinutes(0))
        assertEquals(1, walkMinutes(30))
        assertEquals(2, walkMinutes(100)) // 130 m → 1.6
        assertEquals(5, walkMinutes(300)) // 390 m → 4.9
        assertEquals(7, walkMinutes(400)) // 520 m → 6.5
        assertEquals(17, walkMinutes(1000)) // 1300 m → 16.25
        assertEquals(1, walkMinutes(-5))
    }

    @Test fun walkMinutesBetweenPositions() {
        // About 1.11 km (0.01° of latitude) → 1445 m → 19 min.
        assertEquals(19, walkMinutes(46.67, 11.16, 46.68, 11.16))
    }

    @Test fun walkToFromOnlyForAFoundStopWithARecentPosition() {
        val at = LocalDateTime(2026, 12, 4, 10, 0)
        assertEquals(2, walkToFrom(meran, nearby, at, at.plusMinutes(3L)))
        assertNull(walkToFrom(bozen, nearby, at, at), "not near")
        assertNull(walkToFrom(meran, nearby, at, at.plusMinutes(11L)), "position too old")
        assertNull(walkToFrom(meran, nearby, null, at))
        assertNull(walkToFrom(meran, NearbyState.Idle, at, at))
        assertNull(walkToFrom(null, nearby, at, at))
        assertNull(walkToFrom(address, NearbyState.Found(listOf(address to 10)), at, at), "places have no walk")
    }
}
