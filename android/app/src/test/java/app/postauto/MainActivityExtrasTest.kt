package app.postauto

import app.postauto.core.Station
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MainActivityExtrasTest {
    @Test
    fun unknownIdIgnored() {
        assertNull(stationFromExtras("x") { null })
    }

    @Test
    fun missingIdIgnored() {
        assertNull(stationFromExtras(null) { Station(it, "Bozen") })
    }

    @Test
    fun nameComesFromIndexNotExtra() {
        // Extras' names are never passed in: the name can only come from the index.
        assertEquals(Station("1", "Bozen"), stationFromExtras("1") { Station(it, "Bozen") })
    }
}
