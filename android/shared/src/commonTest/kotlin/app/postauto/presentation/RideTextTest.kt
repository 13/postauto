package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.plusMinutes
import app.postauto.data.Reminder
import app.postauto.data.ReminderKind
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RideTextTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 3, h, m)
    private val words = RideWords("Platform %1\$s", "Track %1\$s", "Change", "Walk", "Cancelled")

    private fun stop(id: String, name: String, arr: LocalDateTime?, dep: LocalDateTime?, platform: String? = null, delay: Long = 0) =
        StopTime(
            id, name, arr, arr?.takeIf { delay != 0L }?.plusMinutes(delay),
            dep, dep?.takeIf { delay != 0L }?.plusMinutes(delay), platform,
        )

    private val train = Leg(
        "R", Mode.TRAIN, "Meran",
        stop("it:1:1", "Bozen, Bahnhof", null, t(7, 5), platform = "3", delay = 2),
        stop("it:1:2", "Lana", t(7, 40), null),
    )
    private val walk = Leg(null, Mode.WALK, "", stop("it:1:2", "Lana", null, t(7, 40)), stop("it:1:3", "Lana, Post", t(7, 44), null))
    private val bus = Leg("211", Mode.BUS, "Meran, Bahnhof", stop("it:1:3", "Lana, Post", null, t(7, 47)), stop("it:1:4", "Meran, Bahnhof", t(8, 5), null))
    private val bus2 = Leg("212", Mode.BUS, "Meran, Bahnhof", stop("it:1:2", "Lana", null, t(7, 45)), stop("it:1:4", "Meran, Bahnhof", t(8, 5), null), cancelled = true)

    private fun details(c: Connection) = Details(null, null, c.legs.map { it to it.stops }, loading = false)

    @Test fun connectionWithWalk() = assertEquals(
        """
        Bozen, Bahnhof → Meran, Bahnhof
        03.12.2026
        07:05 (+2) Bozen, Bahnhof · Track 3
           R → Meran
        07:40 Lana
        Walk · 4 min → Lana, Post
        07:47 Lana, Post
           211 → Meran, Bahnhof
        08:05 Meran, Bahnhof
        """.trimIndent(),
        shareText(details(Connection(listOf(train, walk, bus))), words),
    )

    @Test fun transferBetweenRidesAndCancelledRide() = assertEquals(
        """
        Bozen, Bahnhof → Meran, Bahnhof
        03.12.2026
        07:05 (+2) Bozen, Bahnhof · Track 3
           R → Meran
        07:40 Lana
        Change · 5 min
        07:45 Lana
           212 → Meran, Bahnhof · Cancelled
        08:05 Meran, Bahnhof
        """.trimIndent(),
        shareText(details(Connection(listOf(train, bus2))), words),
    )

    private val dep = Departure(t(9, 0), t(9, 3), "201", Mode.BUS, "Meran", platform = "B", stationId = "it:1:10")
    private val depLeg = Leg("201", Mode.BUS, "Meran", StopTime("it:1:10", "Dorf Tirol", null, null, t(9, 0), t(9, 3)), StopTime(null, "Meran", null, null, null, null))
    private val depStops = listOf(
        stop("it:1:10", "Dorf Tirol", null, t(9, 0), delay = 3),
        stop("it:1:11", "Tirol, Kirche", t(9, 5), t(9, 5), delay = 3),
        stop("it:1:12", "Meran, Bahnhof", t(9, 20), null, delay = 3),
    )

    @Test fun departureBeforeItsStopsLoaded() = assertEquals(
        """
        Dorf Tirol → Meran
        03.12.2026
        09:00 (+3) Dorf Tirol · Platform B
           201 → Meran
        """.trimIndent(),
        shareText(Details(depLeg, dep, emptyList(), loading = true), words),
    )

    @Test fun departureWithStopsEndsAtTheFinalStop() = assertEquals(
        """
        Dorf Tirol → Meran, Bahnhof
        03.12.2026
        09:00 (+3) Dorf Tirol · Platform B
           201 → Meran
        09:20 (+3) Meran, Bahnhof
        """.trimIndent(),
        shareText(Details(depLeg, dep, listOf(depLeg to depStops), loading = false), words),
    )

    @Test fun calendarSpansFirstBoardingToLastArrival() {
        val e = assertNotNull(calendarEvent(details(Connection(listOf(train, walk, bus))), words))
        assertEquals("Bozen, Bahnhof → Meran, Bahnhof", e.title)
        assertEquals(t(7, 5), e.start)
        assertEquals(t(8, 5), e.end)
        assertEquals("Bozen, Bahnhof", e.location)
    }

    @Test fun calendarOfDepartureWithoutStopsIsAMoment() {
        val e = assertNotNull(calendarEvent(Details(depLeg, dep, emptyList(), loading = true), words))
        assertEquals(t(9, 0), e.start)
        assertEquals(t(9, 0), e.end)
    }

    @Test fun getOffAlarmForALaterStopOfADeparture() {
        val d = Details(depLeg, dep, listOf(depLeg to depStops), loading = false)
        val r = assertNotNull(arrivalReminder(d, 0, depStops[2], now = t(8, 0)))
        assertEquals(ReminderKind.ARRIVAL, r.kind)
        assertEquals("it:1:12", r.stationId)
        assertEquals("Meran, Bahnhof", r.stationName)
        assertEquals(t(9, 20), r.planned)
        assertEquals(t(9, 23), r.estimate)
        assertEquals(Reminder.ARRIVAL_LEAD_MINUTES, r.leadMinutes)
        assertEquals("it:1:10", r.boardId)
        assertEquals(t(9, 0), r.boardPlanned)
        assertEquals("201", r.line)
        assertEquals("Meran", r.destination)
    }

    @Test fun noGetOffAlarmAtTheBoardingStopOrWhenTooClose() {
        val d = Details(depLeg, dep, listOf(depLeg to depStops), loading = false)
        assertNull(arrivalReminder(d, 0, depStops[0], now = t(8, 0)))
        // Live arrival 09:23: at 09:20 it is less than lead + 1 min away.
        assertNull(arrivalReminder(d, 0, depStops[2], now = t(9, 21)))
        assertNotNull(arrivalReminder(d, 0, depStops[2], now = t(9, 19)))
        // Already set: still offered, so it can be removed.
        val set = assertNotNull(arrivalReminder(d, 0, depStops[2], now = t(8, 0))).key
        assertNotNull(arrivalReminder(d, 0, depStops[2], now = t(9, 21), active = setOf(set)))
    }

    @Test fun getOffAlarmForALegOfAConnectionButNotForAWalk() {
        val d = details(Connection(listOf(train, walk, bus)))
        val r = assertNotNull(arrivalReminder(d, 2, bus.to, now = t(7, 0)))
        assertEquals("it:1:3", r.boardId)
        assertEquals(t(7, 47), r.boardPlanned)
        assertEquals(t(8, 5), r.planned)
        assertNull(r.estimate)
        assertNull(arrivalReminder(d, 1, walk.to, now = t(7, 0)))
        assertNull(arrivalReminder(d, 5, bus.to, now = t(7, 0)))
    }

    @Test fun summaryOfAConnection() {
        val s = assertNotNull(rideSummary(details(Connection(listOf(train, walk, bus)))))
        assertEquals("Bozen, Bahnhof" to "Meran, Bahnhof", s.from to s.to)
        assertEquals(t(7, 5) to t(7, 7), s.departs to s.departsLive)
        assertEquals(t(8, 5), s.arrives)
        assertNull(s.arrivesLive)
        assertEquals(DurationParts(1, 0), s.duration)
        assertEquals(1, s.changes, "the walk is no change")
        assertEquals(0, rideSummary(details(Connection(listOf(bus))))!!.changes)
        // A departure has none: its header is the line.
        val dep = Departure(t(7, 47), null, "211", Mode.BUS, "Meran, Bahnhof", stationId = "it:1:3")
        assertNull(rideSummary(Details(bus, dep, listOf(bus to emptyList()), loading = false)))
    }

    @Test fun reminderRingsLeadMinutesBeforeTheLiveTime() {
        val r = Reminder("it:1:3", "Lana, Post", "211", Mode.BUS, "Meran", t(7, 47), leadMinutes = 5)
        assertEquals(t(7, 42), reminderTime(r))
        assertEquals(t(7, 45), reminderTime(r.copy(estimate = t(7, 50))))
    }

    @Test fun departureReminderCarriesTheLiveTime() {
        // 18:30 planned, live 18:31: it rings at 18:26 and says so.
        val dep = Departure(t(18, 30), t(18, 31), "211", Mode.BUS, "Meran", stationId = "it:1:3")
        val r = assertNotNull(departureReminder(Details(bus, dep, emptyList(), loading = false), t(18, 0), 5, "Tscherms"))
        assertEquals(t(18, 30) to t(18, 31), r.planned to r.estimate)
        assertEquals(t(18, 26), reminderTime(r))
        assertEquals("it:1:3|211|${t(18, 30)}", r.key, "the key stays the planned time")
        // Without live data: the timetable.
        val offline = assertNotNull(departureReminder(Details(bus, dep.copy(estimated = null), emptyList(), loading = false), t(18, 0), 5, "Tscherms"))
        assertEquals(t(18, 25), reminderTime(offline))
        // A connection's first ride: its live departure.
        val c = assertNotNull(departureReminder(details(Connection(listOf(train, walk, bus))), t(6, 0), 5, null))
        assertEquals(t(7, 7) to t(7, 2), c.estimate to reminderTime(c))
        // Too close (live): none.
        assertNull(departureReminder(Details(bus, dep, emptyList(), loading = false), t(18, 26), 5, "Tscherms"))
    }
}
