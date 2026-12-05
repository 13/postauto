package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.hm
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The walk row and which connections it makes pointless: Meran Bahnhof → Theaterplatz (about 720 m apart). */
class WalkTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 7, h, m)

    private fun st(name: String, dep: LocalDateTime? = null, arr: LocalDateTime? = null, lat: Double? = null, lon: Double? = null) =
        StopTime(null, name, arr, null, dep, null, lat = lat, lon = lon)

    private fun bus(dep: LocalDateTime, arr: LocalDateTime, depLive: LocalDateTime? = null, arrLive: LocalDateTime? = null) = Connection(
        listOf(Leg("1", Mode.BUS, "Theaterplatz", st("A", dep).copy(depEstimated = depLive), st("B", arr = arr).copy(arrEstimated = arrLive))),
    )

    private val efaWalk = Connection(
        listOf(
            Leg(
                null, Mode.WALK, "", st("Bahnhof", t(10, 0), lat = 46.672767, lon = 11.149555),
                StopTime(null, "Theaterplatz", LocalDateTime(2026, 12, 7, 10, 11, 57), null, null, null, lat = 46.670877, lon = 11.158631),
                path = listOf(46.672767 to 11.149555, 46.670877 to 11.158631), meters = 798,
            ),
        ),
    )

    /** The estimate for the same pair: 724 m straight × 1.3 at 80 m/min = 11.8 → 12 min, 941 m. */
    private val estimate = estimatedWalk("Bahnhof", 46.672767, 11.149555, "Theaterplatz", 46.670877, 11.158631)!!

    @Test fun estimateUsesThePickersWalk() {
        assertEquals(12, estimate.minutes)
        assertEquals(941, estimate.meters)
        assertTrue(estimate.estimated)
        assertNull(estimate.leaves, "untimed")
        assertNull(estimatedWalk("A", null, null, "B", 46.6, 11.1), "no position, no estimate")
    }

    @Test fun efasWalkOnlyJourneyWinsOverTheEstimate() {
        val w = walkFor(listOf(bus(t(10, 0), t(10, 3)), efaWalk), estimate, t(10, 0), arriveBy = false)!!
        assertFalse(w.estimated)
        assertEquals(12, w.minutes) // 11:57 rounded up
        assertEquals(798, w.meters)
        assertEquals(2, w.path.size)
        assertEquals("10:00", w.leaves!!.hm())
        assertEquals("10:12", w.arrives!!.hm())
    }

    @Test fun estimateWhenEfaHasNoWalk() {
        val w = walkFor(listOf(bus(t(10, 0), t(10, 3))), estimate, t(10, 0), arriveBy = false)!!
        assertTrue(w.estimated)
        assertEquals("10:12", w.arrives!!.hm())
    }

    @Test fun theOfflinePlannersWalkIsAnEstimate() {
        // The offline planner walks between stops within 400 m (slow pace + 1 min buffer), without a distance.
        val planner = Connection(listOf(efaWalk.legs[0].copy(meters = null, path = emptyList())))
        assertEquals(estimate.minutes, walkFor(listOf(planner), estimate, t(10, 0), arriveBy = false)!!.minutes)
        assertTrue(walkFor(listOf(planner), estimate, t(10, 0), arriveBy = false)!!.estimated, "the picker's estimate first")
        val only = walkFor(listOf(planner), null, t(10, 0), arriveBy = false)!!
        assertTrue(only.estimated)
        assertEquals(12, only.minutes)
    }

    @Test fun noWalkRowBeyondTheLimit() {
        // Meran Bahnhof → Untermais: 1.9 km straight, ~31 min on foot.
        val far = estimatedWalk("Bahnhof", 46.673854, 11.149166, "Untermais", 46.656821, 11.148975)!!
        assertEquals(31, far.minutes)
        assertNull(walkFor(emptyList(), far, t(10, 0), arriveBy = false))
        assertNotNull(walkFor(emptyList(), far.copy(minutes = WALK_OFFER_MAX_MINUTES), t(10, 0), arriveBy = false), "the limit itself is offered")
        assertNull(walkFor(emptyList(), far.copy(minutes = WALK_OFFER_MAX_MINUTES + 1), t(10, 0), arriveBy = false))
        // A long walk hides nothing.
        val buses = listOf(bus(t(10, 30), t(11, 0)))
        assertEquals(buses, connectionRows(buses, null, arriveBy = false))
    }

    @Test fun busesThatDoNotSaveThreeMinutesAreLeftOut() {
        val w = estimate.timed(t(10, 0), arriveBy = false) // arrives 10:12
        val rows = listOf(
            bus(t(10, 0), t(10, 3)), // saves 9
            bus(t(10, 5), t(10, 9)), // saves exactly 3: kept
            bus(t(10, 7), t(10, 10)), // saves 2
            bus(t(10, 10), t(10, 13)), // later than walking
            efaWalk, // never a row of its own
        )
        assertEquals(listOf("10:00", "10:05"), connectionRows(rows, w, arriveBy = false).map { it.departure.planned!!.hm() })
    }

    @Test fun liveTimesCount() {
        val w = estimate.timed(t(10, 0), arriveBy = false)
        assertTrue(pointlessNextToWalk(bus(t(10, 0), t(10, 3), arrLive = t(10, 11)), w, arriveBy = false), "6 min late: walking is as quick")
        assertFalse(pointlessNextToWalk(bus(t(10, 7), t(10, 10), arrLive = t(10, 8)), w, arriveBy = false))
    }

    @Test fun arriveByComparesWhenYouHaveToLeave() {
        val w = walkFor(listOf(efaWalk), null, t(10, 0), arriveBy = true)!!
        assertEquals("09:48", w.leaves!!.hm()) // "leave by 09:48"
        assertEquals("10:00", w.arrives!!.hm())
        val rows = listOf(
            bus(t(9, 41), t(9, 44)), // would have to leave before walking
            bus(t(9, 49), t(9, 52)), // only 1 min later
            bus(t(9, 51), t(9, 54)), // 3 min later: kept
            bus(t(9, 56), t(9, 59)),
        )
        assertEquals(listOf("09:51", "09:56"), connectionRows(rows, w, arriveBy = true).map { it.departure.planned!!.hm() })
    }

    @Test fun walkOnlyJourneysAreNeverRows() {
        assertTrue(isWalkOnly(efaWalk))
        assertFalse(isWalkOnly(bus(t(10, 0), t(10, 3))))
        assertEquals(emptyList(), connectionRows(listOf(efaWalk), null, arriveBy = false))
    }

    @Test fun walkAsDetails() {
        val c = walkFor(listOf(efaWalk), null, t(10, 0), arriveBy = false)!!.asConnection()
        assertEquals(1, c.legs.size)
        assertEquals(Mode.WALK, c.legs[0].mode)
        assertEquals(798, c.legs[0].meters)
        assertEquals(0, c.transfers)
        assertEquals("Theaterplatz", c.arrival.name)
    }

    @Test fun rowPartsShowWalksButNotPlatformChanges() {
        val ride1 = Leg("221", Mode.BUS, "Meran", st("Tirol", t(8, 47)), st("Rennweg", arr = t(9, 0)))
        val platform = Leg(null, Mode.WALK, "", st("Rennweg", t(9, 0)), st("Rennweg", arr = t(9, 0)))
        val ride2 = Leg("1", Mode.BUS, "Theaterplatz", st("Rennweg", t(9, 2)), st("Theaterplatz", arr = t(9, 4)))
        val parts = rowParts(Connection(listOf(ride1, platform, ride2)))
        assertEquals(listOf("221", "1"), parts.map { it.leg.line }, "a walk of no time is no part of the row")
        val timeless = Leg(null, Mode.WALK, "", st("Rennweg"), st("Theaterplatz"))
        assertEquals(listOf(null, null), rowParts(Connection(listOf(ride1, timeless))).map { it.walkMinutes })
        assertTrue(rowParts(Connection(listOf(ride1, timeless)))[1].walk)
        assertEquals(1, walkLegMinutes(Leg(null, Mode.WALK, "", st("A", t(9, 0)), StopTime(null, "B", LocalDateTime(2026, 12, 7, 9, 0, 20), null, null, null))))
        assertNull(walkLegMinutes(ride1))
    }
}
