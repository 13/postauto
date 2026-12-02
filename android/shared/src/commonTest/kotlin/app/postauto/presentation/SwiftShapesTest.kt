package app.postauto.presentation

import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Station
import app.postauto.core.StopTime
import app.postauto.core.Connection
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SwiftShapesTest {
    @Test fun foundStopsKeepOrderAndDistance() {
        val a = Station("it:1", "A")
        val b = Station("it:2", "B")
        assertEquals(listOf(StationDistance(a, 120), StationDistance(b, 900)), NearbyState.Found(listOf(a to 120, b to 900)).foundStops())
    }

    @Test fun otherStatesHaveNoStops() {
        assertNull(NearbyState.Locating.foundStops())
        assertNull(NearbyState.Failed(NearbyState.Reason.DENIED).foundStops())
    }

    @Test fun detailsLegsAsNamedPairs() {
        val st = StopTime("it:1", "A", null, null, null, null)
        val leg = Leg("221", Mode.BUS, "Merano", st, st)
        val d = Details(null, null, listOf(leg to listOf(st)), loading = false)
        assertEquals(listOf(LegStops(leg, listOf(st))), d.legList())
    }

    @Test fun connectionDurationAsParts() {
        val a = StopTime("it:1", "A", null, null, LocalDateTime(2026, 12, 1, 9, 50), null)
        val b = StopTime("it:2", "B", LocalDateTime(2026, 12, 1, 11, 2), null, null, null)
        assertEquals(DurationParts(1, 12), Connection(listOf(Leg("221", Mode.BUS, "B", a, b))).durationParts())
        assertNull(Connection(listOf(Leg("221", Mode.BUS, "B", a, a.copy(depPlanned = null)))).durationParts())
    }

    @Test fun minutesBetweenNullableTimes() {
        assertEquals(7, minutesBetween(LocalDateTime(2026, 12, 1, 9, 50), LocalDateTime(2026, 12, 1, 9, 57)))
        assertNull(minutesBetween(null, LocalDateTime(2026, 12, 1, 9, 57)))
    }
}
