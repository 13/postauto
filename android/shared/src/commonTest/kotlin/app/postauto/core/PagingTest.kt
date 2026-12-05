package app.postauto.core

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PagingTest {
    private fun t(h: Int, m: Int = 0) = LocalDateTime(2026, 12, 1, h, m)

    private fun conn(dep: LocalDateTime, minutes: Long, line: String = "1") = Connection(
        listOf(Leg(line, Mode.BUS, "X", StopTime("a", "A", null, null, dep, null), StopTime("b", "B", dep.plusMinutes(minutes), null, null, null))),
    )

    /** A forward search over [all] (sorted by departure) like the timetable's, returning at most [page] from a time. */
    private class Search(val all: List<Connection>, val page: Int) {
        val asked = mutableListOf<LocalDateTime>()
        fun run(from: LocalDateTime): List<Connection> {
            asked += from
            return all.filter { it.departure.planned!! >= from }.take(page)
        }
    }

    private fun hm(c: Connection) = c.departure.planned!!.hm() + "-" + c.arrival.planned!!.hm()

    @Test fun arriveByKeepsLatestArrivingInTime() {
        // Every 10 minutes from 06:00, 25 minutes each.
        val all = (0 until 60).map { conn(t(6).plusMinutes(it * 10L), 25) }
        assertEquals("09:35-10:00", hm(connectionsArrivingBy(t(10), 1, 5, Search(listOf(conn(t(9, 35), 25)), 5)::run).single())) // at the target counts
        val s = Search(all, page = 5)
        val r = connectionsArrivingBy(t(10), limit = 3, pageSize = 5, search = s::run)
        // 09:30 arrives 09:55; 09:40 would arrive 10:05.
        assertEquals(listOf("09:10-09:35", "09:20-09:45", "09:30-09:55"), r.map(::hm))
        assertEquals(t(7), s.asked.first()) // the window starts 3 h before the target
        // Paged forward (more than one page in the window) and stopped once departures passed the target.
        assertTrue(s.asked.size > 1)
        assertTrue(s.asked.last() <= t(10))
    }

    @Test fun arriveByWidensForRareService() {
        // Two buses a day: 06:00 and 16:00, an hour each. Arrive by 15:00: only the morning bus, 9 h earlier.
        val all = listOf(conn(t(6), 60), conn(t(16), 60))
        val s = Search(all, page = 20)
        val r = connectionsArrivingBy(t(15), limit = 12, pageSize = 20, search = s::run)
        assertEquals(listOf("06:00-07:00"), r.map(::hm))
        assertEquals(listOf(t(12), t(3)), s.asked)
    }

    @Test fun arriveByDropsDominatedAcrossPages() {
        // The slow 09:00 bus (page 1) arrives after the 09:10 fast one (page 2): no use.
        val all = listOf(conn(t(8, 50), 20), conn(t(9), 55), conn(t(9, 10), 30), conn(t(9, 20), 30))
        val r = connectionsArrivingBy(t(10), limit = 12, pageSize = 2, search = Search(all, 2)::run)
        assertEquals(listOf("08:50-09:10", "09:10-09:40", "09:20-09:50"), r.map(::hm))
    }

    @Test fun arriveByNothingInTime() {
        val all = listOf(conn(t(9, 50), 30))
        assertTrue(connectionsArrivingBy(t(10), limit = 12, pageSize = 20, search = Search(all, 20)::run).isEmpty())
    }

    /** Departure rows (just their planned times), [every] minutes from 00:00 to 23:59, at most [limit] from a time. */
    private class Rows(val every: Int, val limit: Int) {
        val asked = mutableListOf<LocalDateTime>()
        val all = (0 until 24 * 60 step every).map { LocalDateTime(2026, 12, 1, it / 60, it % 60) }
        fun fetch(from: LocalDateTime): List<LocalDateTime> {
            asked += from
            return all.filter { it >= from }.take(limit)
        }
    }

    @Test fun earlierRowsReachTheFirstShown() = runTest {
        val rows = Rows(every = 10, limit = 40)
        val r = rowsBefore(t(12), 40, { it }) { rows.fetch(it) }
        assertEquals((1..6).map { t(11).plusMinutes((it - 1) * 10L) }, r) // 11:00 … 11:50, nothing from 12:00 on
        assertEquals(listOf(t(11)), rows.asked)
    }

    @Test fun earlierNarrowsInsteadOfLeavingAGap() = runTest {
        // A bus a minute and pages of 20: a 60 min window would end at 11:19 and leave 11:20 … 11:59 out.
        val rows = Rows(every = 1, limit = 20)
        val r = rowsBefore(t(12), 20, { it }) { rows.fetch(it) }
        assertEquals(listOf(t(11), t(11, 45)), rows.asked)
        assertEquals((45..59).map { t(11, it) }, r)
    }

    @Test fun earlierWidensAtAQuietStop() = runTest {
        val rows = Rows(every = 6 * 60, limit = 40) // 00:00, 06:00, 12:00, 18:00
        val r = rowsBefore(t(18), 40, { it }) { rows.fetch(it) }
        assertEquals(listOf(t(6), t(12)), r)
        assertEquals(listOf(t(17), t(14), t(2)), rows.asked)
    }

    @Test fun earlierFindsTheEveningBeforeAtABusyStop() = runTest {
        // Every 10 min from 06:00 to 21:50 on two days, pages of 40. Before 06:00 of the second day: the 16 h window
        // (from 14:00) holds 48 rows and ends before 06:00, the 4 h one nothing; the window between finds the evening.
        val all = listOf(1, 2).flatMap { d -> (6 * 60 until 22 * 60 step 10).map { LocalDateTime(2026, 12, d, it / 60, it % 60) } }
        val asked = mutableListOf<LocalDateTime>()
        val first = LocalDateTime(2026, 12, 2, 6, 0)
        val r = rowsBefore(first, 40, { it }) { from -> asked += from; all.filter { it >= from }.take(40) }
        assertTrue(r.isNotEmpty())
        assertEquals(LocalDateTime(2026, 12, 1, 21, 50), r.last())
        assertTrue(r.all { it.dayOfMonth == 1 })
        assertTrue(asked.size <= 8, "asked $asked")
    }
}
