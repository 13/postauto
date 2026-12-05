package app.postauto.presentation

import app.postauto.core.EfaParser
import app.postauto.core.Mode
import app.postauto.core.hm
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Journeys with a walk at the start or end, as EFA plans them with `useProxFootSearch=1` (trimmed live answers of
 * 7 Dec 2026): Dorf Tirol → Meran Theaterplatz is 221 to Rennweg and 174 m on foot (as in the official STA app), and
 * Meran Therme → Theaterplatz has a 535 m walk to the 1 and EFA's walk-only journey.
 */
class WalkLegsTest {
    private val journeys = EfaParser.connections(javaClass.getResource("/efa/trip_tirol_walk_end.json")!!.readText())
    private val tirol = journeys[0]
    private val walkFirst = journeys[1]
    private val walkOnly = journeys[2]

    @Test fun trailingFootpathIsAWalkLeg() {
        assertEquals(listOf(Mode.BUS, Mode.WALK), tirol.legs.map { it.mode })
        val walk = tirol.legs[1]
        assertNull(walk.line)
        assertEquals(174, walk.meters)
        assertEquals(16, walk.path.size, "EFA's way on foot for the map")
        assertEquals("it:22021:209", walk.from.stationId)
        assertEquals("Meran, Rennweg", walk.from.name)
        assertEquals("it:22021:2014", walk.to.stationId)
        assertEquals("Meran, Theaterplatz", walk.to.name)
    }

    @Test fun rowOfBusThenWalk() {
        assertEquals(0, tirol.transfers, "a walk at the end is not a change: \"direct\"")
        assertEquals(LocalDateTime(2026, 12, 7, 8, 47), tirol.departure.planned, "the bus leaves 08:47")
        assertEquals(LocalDateTime(2026, 12, 7, 9, 3), tirol.arrival.planned, "on foot at Theaterplatz 09:03")
        assertEquals(16L, tirol.duration!!.inWholeMinutes, "the walk counts")
        val parts = rowParts(tirol)
        assertEquals(listOf("221", null), parts.map { it.leg.line })
        assertEquals(listOf(false, true), parts.map { it.walk })
        assertEquals(listOf(null, 3), parts.map { it.walkMinutes })
    }

    @Test fun rowOfWalkThenBus() {
        assertEquals(0, walkFirst.transfers)
        assertEquals("08:50", walkFirst.departure.planned!!.hm(), "when to leave: the walk's start")
        assertEquals("08:58", walkFirst.legs[1].from.planned!!.hm(), "the bus")
        assertEquals(535, walkFirst.legs[0].meters)
        assertEquals(listOf(8, null), rowParts(walkFirst).map { it.walkMinutes })
        assertEquals(listOf(true, false), rowParts(walkFirst).map { it.walk })
    }

    @Test fun walkOnlyJourneyStillBecomesTheWalkRow() {
        assertTrue(isWalkOnly(walkOnly))
        assertTrue(!isWalkOnly(tirol) && !isWalkOnly(walkFirst), "journeys with walk legs are normal connections")
        val at = LocalDateTime(2026, 12, 7, 8, 40)
        val walk = walkFor(listOf(walkFirst, walkOnly), null, at, arriveBy = false)!!
        assertEquals(5, walk.minutes) // 4:12 rounded up
        assertEquals(280, walk.meters)
        // Walking 08:40 → 08:45 beats walking to the 1 and riding it (08:59): that one is left out.
        assertEquals(emptyList(), connectionRows(listOf(walkFirst, walkOnly), walk, arriveBy = false))
        // Dorf Tirol is no walk: its bus-and-walk journey is a row like any other.
        assertNull(walkFor(listOf(tirol), null, at, arriveBy = false))
        assertEquals(listOf(tirol), connectionRows(listOf(tirol), null, arriveBy = false))
    }
}
