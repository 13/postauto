package app.postauto.widget

import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.PlaceKind
import app.postauto.core.Station
import app.postauto.core.plusMinutes
import app.postauto.data.Favorite
import app.postauto.presentation.lineKey
import app.postauto.core.Source
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WidgetModelTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 2, h, m)

    private fun row(h: Int, m: Int, late: Int? = null) =
        WidgetRow(t(h, m), late?.let { t(h, m + it) }, null, "201", Mode.BUS, "Meran", cancelled = false)

    private val data = WidgetData(
        "a|",
        listOf(row(10, 0), row(10, 10, late = 5), row(10, 30), row(11, 0)),
        Source.LIVE,
        fetchedAt = t(9, 50),
    )

    @Test
    fun departedBusesDropAMinuteAfterTheyActuallyLeave() {
        assertEquals(4, data.upcoming(t(10, 0)).size)
        assertEquals(3, data.upcoming(t(10, 1)).size)
        // 10:10 is 5 minutes late: still shown at 10:12, gone at 10:16.
        assertEquals(3, data.upcoming(t(10, 12)).size)
        assertEquals(2, data.upcoming(t(10, 16)).size)
    }

    @Test
    fun nextChangeIsTheNextBusLeavingOrLiveDataTurningStale() {
        assertEquals(t(10, 1), data.nextChange(t(9, 55)))
        assertEquals(t(10, 16), data.nextChange(t(10, 5)))
        // Fetched 09:50 → stale at 10:20, before the 10:30 bus leaves.
        assertEquals(t(10, 20), data.nextChange(t(10, 17)))
        assertEquals(t(10, 31), data.nextChange(t(10, 20)))
        assertNull(data.nextChange(t(11, 5)))
    }

    @Test
    fun offlineDataNeverTurnsStale() {
        val offline = data.copy(source = Source.OFFLINE)
        assertFalse(offline.isStale(t(12, 0)))
        assertEquals(t(10, 31), offline.nextChange(t(10, 20)))
        assertTrue(data.isStale(t(10, 21)))
        assertFalse(data.isStale(t(10, 20)))
    }

    @Test
    fun emptyBoardIsNotRunningLow() {
        assertFalse(WidgetData("a|", emptyList(), Source.LIVE, t(9, 29)).runningLow(t(10, 0)))
    }

    @Test
    fun departedRowsMakeItRunLow() {
        val d = WidgetData("a|", listOf(row(10, 0), row(10, 2), row(11, 0)), Source.LIVE, t(9, 59))
        assertTrue(d.runningLow(t(10, 5)))
    }

    @Test
    fun redrawSkipsLiveFetchWhenScreenOff() {
        val target = WidgetTarget("a", "A", null, null)
        val now = t(10, 20) // data fetched 30 min ago, running low
        assertTrue(data.runningLow(now))
        assertFalse(needsLoad(data, target, loading = false, interactive = false, now = now))
        assertTrue(needsLoad(data, target, loading = false, interactive = true, now = now))
        // An hour-old fetch is refreshed even with the screen off, like the periodic worker.
        assertTrue(needsLoad(data, target, loading = false, interactive = false, now = t(10, 50)))
        // Nothing shown yet: always load.
        assertTrue(needsLoad(null, target, loading = false, interactive = false, now = now))
        assertFalse(needsLoad(null, target, loading = true, interactive = true, now = now))
        assertFalse(needsLoad(data, null, loading = false, interactive = true, now = now))
    }

    @Test
    fun runningLowOnlyOnceFewRowsAreLeftAndDataIsNotBrandNew() {
        assertFalse(data.runningLow(t(10, 5)))
        assertTrue(data.runningLow(t(10, 20)))
        assertFalse(data.copy(fetchedAt = t(10, 18)).runningLow(t(10, 20)))
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val d = data.copy(rows = data.rows + WidgetRow(t(12, 0), null, t(12, 45), "", Mode.TRAIN, "Bozen", true, transfers = 2))
        assertEquals(d, WidgetData.decode(d.encode()))
    }

    @Test
    fun encodeDecodeKeepsTrackedAndDelaysAt() {
        val d = data.copy(
            rows = listOf(row(10, 0).copy(tracked = true), row(10, 10)),
            source = Source.OFFLINE,
            delaysAt = t(9, 45),
        )
        val back = WidgetData.decode(d.encode())!!
        assertEquals(d, back)
        assertTrue(back.rows[0].tracked)
        assertEquals(t(9, 45), back.delaysAt)
    }

    @Test
    fun oldEncodingDecodesWithDefaults() {
        val old = """{"k":"a|","s":"OFFLINE","at":"2026-12-02T09:50","r":[{"p":"2026-12-02T10:00","e":null,"a":null,""" +
            """"l":"201","m":"BUS","t":"Meran","c":false,"x":0}]}"""
        val d = WidgetData.decode(old)!!
        assertFalse(d.rows[0].tracked)
        assertNull(d.delaysAt)
    }

    @Test
    fun backupDelaysGoStale() {
        val offline = data.copy(source = Source.OFFLINE, delaysAt = t(9, 50))
        assertFalse(offline.isStale(t(10, 20)))
        assertTrue(offline.isStale(t(10, 21)))
        assertEquals(t(10, 20), offline.nextChange(t(10, 17)))
        // Without delays an offline board never goes stale.
        assertFalse(offline.copy(delaysAt = null).isStale(t(12, 0)))
    }

    @Test
    fun unreadableDataIsNull() {
        assertNull(WidgetData.decode(null))
        assertNull(WidgetData.decode("{}"))
        assertNull(WidgetData.decode("not json"))
    }

    @Test
    fun liveFetchSkippedWhileScreenOffUnlessHourOld() {
        assertEquals(
            listOf(true, true, false, true, true),
            listOf(
                shouldFetchLive(true, null), shouldFetchLive(true, 5), shouldFetchLive(false, 5),
                shouldFetchLive(false, 60), shouldFetchLive(false, null),
            ),
        )
    }

    @Test
    fun favouriteFilterAppliesToDepartureRowsAndDataKey() {
        val a = Station("a", "A")
        val unfiltered = WidgetTarget.of(Favorite(a, null))
        assertEquals("a|", unfiltered.dataKey) // data stored before filters existed still matches
        assertEquals(16, unfiltered.fetchLimit)
        val filtered = WidgetTarget.of(Favorite(a, null, setOf(lineKey("201", "Meran"))))
        assertEquals("a|", filtered.key)
        assertTrue(filtered.dataKey != filtered.key, "a changed filter needs new rows")
        assertTrue(filtered.fetchLimit > unfiltered.fetchLimit)
        val deps = (0 until 40).map { i ->
            Departure(t(10, 0).plusMinutes(i.toLong()), null, if (i % 3 == 0) "201" else "202", Mode.BUS, "Meran", stationId = "a")
        }
        val rows = departureRows(filtered, deps)
        assertEquals(14, rows.size)
        assertTrue(rows.all { it.line == "201" })
        assertEquals(16, departureRows(unfiltered, deps).size)
        // Connections are not filtered.
        assertTrue(WidgetTarget.of(Favorite(a, Station("b", "B"), setOf("x|y"))).lines.isEmpty())
    }

    @Test
    fun automaticChoiceSkipsPlaces() {
        val a = Station("a", "A")
        val b = Station("b", "B")
        val address = Station("streetID:1", "Meran, Rennweg 10", kind = PlaceKind.ADDRESS, lat = 46.67, lon = 11.16)
        assertEquals("b|", automaticTarget(listOf(Favorite(address, a), Favorite(a, address), Favorite(b, null)), null)?.key)
        assertEquals("a|b", automaticTarget(listOf(Favorite(address, b)), Favorite(a, b))?.key)
        assertNull(automaticTarget(listOf(Favorite(address, b)), Favorite(address, a)))
        assertNull(automaticTarget(emptyList(), null))
    }

    @Test
    fun aRunningLoadAsksForARedrawWhenItsSpinnerExpires() {
        val since = 1_000_000L
        assertEquals(since + WidgetKeys.LOADING_TIMEOUT_MS, loadingEndsAt(since, since + 5_000))
    }

    @Test
    fun anExpiredOrMissingLoadAsksForNoRedraw() {
        val since = 1_000_000L
        // In the past it would fire at once, redraw, and schedule itself again: a busy loop.
        assertNull(loadingEndsAt(since, since + WidgetKeys.LOADING_TIMEOUT_MS))
        assertNull(loadingEndsAt(null, since))
    }
}
