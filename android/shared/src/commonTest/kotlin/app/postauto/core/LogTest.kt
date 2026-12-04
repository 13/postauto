package app.postauto.core

import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LogTest {
    @Test fun keepsLinesInOrderBelowCapacity() {
        val b = LogBuffer(3)
        assertEquals(emptyList(), b.lines())
        b.add("a")
        b.add("b")
        assertEquals(listOf("a", "b"), b.lines())
    }

    @Test fun dropsOldestWhenFull() {
        val b = LogBuffer(3)
        (1..7).forEach { b.add("$it") }
        assertEquals(listOf("5", "6", "7"), b.lines())
        b.add("8")
        assertEquals(listOf("6", "7", "8"), b.lines())
    }

    @Test fun clearEmptiesAndStartsOver() {
        val b = LogBuffer(2)
        (1..5).forEach { b.add("$it") }
        b.clear()
        assertEquals(emptyList(), b.lines())
        b.add("x")
        assertEquals(listOf("x"), b.lines())
    }

    @Test fun capacityMustBePositive() {
        assertFailsWith<IllegalArgumentException> { LogBuffer(0) }
    }

    @Test fun lineFormat() {
        assertEquals("01-05 07:03:09.042 W realtime: boom", Log.line(LocalDateTime(2026, 1, 5, 7, 3, 9, 42_000_000), 'W', "realtime", "boom"))
    }

    @Test fun logGoesIntoTheBuffer() {
        Log.w("test", "marker-unique")
        assertTrue(Log.lines().last().endsWith("W test: marker-unique"))
        assertTrue(Log.lines().size <= 300)
    }

    @Test fun scrubDropsUrlQueriesAndCoordinates() {
        assertEquals(
            "Client request(GET https://efa.sta.bz.it/apb/XML_STOPFINDER_REQUEST?…) invalid",
            Log.scrub("Client request(GET https://efa.sta.bz.it/apb/XML_STOPFINDER_REQUEST?name_sf=Meran%20Rennweg&type_sf=any) invalid"),
        )
        assertEquals("near … / …", Log.scrub("near 46.671246 / 11.159587"))
        // Short numbers (sizes, times, versions) stay.
        assertEquals("took 1.25 s, 12 MB, v0.4.0", Log.scrub("took 1.25 s, 12 MB, v0.4.0"))
    }
}
