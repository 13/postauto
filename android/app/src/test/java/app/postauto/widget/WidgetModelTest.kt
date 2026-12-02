package app.postauto.widget

import app.postauto.core.Mode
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
    fun unreadableDataIsNull() {
        assertNull(WidgetData.decode(null))
        assertNull(WidgetData.decode("{}"))
        assertNull(WidgetData.decode("not json"))
    }
}
