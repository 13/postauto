package app.postauto.presentation

import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RowWindowTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 4, h, m)

    /** Rows every 10 min from 10:00 to 13:50; the board was loaded from 12:00 (earlier ones came with "Earlier"). */
    private val rows = (0 until 24).map { t(10 + it / 6, it % 6 * 10) }
    private val w = RowWindow(anchor = t(12, 0))

    private fun shown(w: RowWindow) = windowed(rows, { it }, w)

    @Test fun newBoardShowsFive() {
        assertEquals((0 until 5).map { t(12, it * 10) }, shown(w))
        assertEquals(0, hiddenBefore(rows, { it }, RowWindow(anchor = t(10, 0))))
        assertEquals(7, hiddenAfter(rows, { it }, w))
        assertEquals(12, hiddenBefore(rows, { it }, w))
    }

    @Test fun eachTapAddsThree() {
        val later = revealAfter(rows, { it }, w)
        assertEquals(8, shown(later).size)
        assertEquals(t(13, 10), shown(later).last())
        val earlier = revealBefore(rows, { it }, later)
        assertEquals(listOf(t(11, 30), t(11, 40), t(11, 50), t(12, 0)), shown(earlier).take(4))
        assertEquals(11, shown(earlier).size)
    }

    @Test fun fewerAtTheEnd() {
        var x = w
        repeat(3) { x = revealAfter(rows, { it }, x) } // 8, 11, 12 (only 12 from 12:00 on)
        assertEquals(12, shown(x).size)
        assertEquals(0, hiddenAfter(rows, { it }, x))
    }

    @Test fun shortBoardDoesNotBuildAReserve() {
        val three = rows.takeLast(3) // 13:30, 13:40, 13:50
        val sw = RowWindow(anchor = t(13, 30))
        assertEquals(3, windowed(three, { it }, sw).size)
        // "Later" with nothing more loaded keeps five (not eight), so rows fetched later show three at a time.
        assertEquals(5, revealAfter(three, { it }, sw).after)
        assertEquals(INITIAL_ROWS, revealAfter(three + listOf(t(14, 0)), { it }, sw).after)
        val more = three + (0 until 6).map { t(14, it * 10) }
        assertEquals(8, revealAfter(more, { it }, sw).after)
    }

    @Test fun rowsWithoutTimeBelongToTheBoard() {
        val r = listOf<LocalDateTime?>(t(11, 0), null, t(12, 0))
        assertEquals(listOf(null, t(12, 0)), windowed(r, { it }, w))
    }

    @Test fun anchorIsTheEarliestPlanned() {
        // A delayed bus listed after a later one still opens the board.
        assertEquals(t(12, 0), anchorOf(listOf(t(12, 5), t(12, 0), t(12, 10)), { it }))
    }

    /**
     * Line 221 as reported: the day starts at 06:34 and ends at 20:47. Yesterday's evening and today's morning are
     * loaded; the board was loaded from 07:15.
     */
    private fun d(day: Int, h: Int, m: Int) = LocalDateTime(2026, 12, day, h, m)
    private val day221 = listOf(d(4, 18, 47), d(4, 19, 17), d(4, 19, 47), d(4, 20, 17), d(4, 20, 47), d(5, 6, 34)) +
        (0 until 10).map { d(5, 7 + it / 2, if (it % 2 == 0) 15 else 45) }
    private val w221 = RowWindow(anchor = d(5, 7, 15))

    @Test fun earlierFillsTodayBeforeGoingIntoYesterday() {
        assertTrue(earlierReady(day221, { it }, w221)) // today's one row, and yesterday's after it: today is complete
        val one = revealBefore(day221, { it }, w221)
        assertEquals(listOf(d(5, 6, 34), d(5, 7, 15)), windowed(day221, { it }, one).take(2))
        assertTrue(earlierReady(day221, { it }, one))
        val two = revealBefore(day221, { it }, one)
        assertEquals(listOf(d(4, 19, 47), d(4, 20, 17), d(4, 20, 47), d(5, 6, 34)), windowed(day221, { it }, two).take(4))
        // Two rows of yesterday left and nothing loaded before them: not known to be all, so fetch first.
        assertFalse(earlierReady(day221, { it }, two))
        assertEquals(listOf(d(4, 18, 47), d(4, 19, 17)), windowed(day221, { it }, revealBefore(day221, { it }, two)).take(2))
    }

    @Test fun earlierNeedsAFetchWhileTodaysRowsMayGoOn() {
        // Only today's 06:34 is loaded before the board: there may be more of today before it.
        val rows = day221.drop(5)
        assertFalse(earlierReady(rows, { it }, w221))
    }

    @Test fun laterStopsAtTheEndOfTheDay() {
        val evening = listOf(d(5, 19, 47), d(5, 20, 17), d(5, 20, 47), d(6, 6, 34), d(6, 7, 15), d(6, 7, 45), d(6, 8, 15))
        val w2 = RowWindow(anchor = d(5, 19, 47), after = 5) // 19:47 … 07:15
        assertFalse(laterReady(evening, { it }, w2)) // two of tomorrow's loaded, more may follow: fetch first
        assertEquals(listOf(d(6, 7, 45), d(6, 8, 15)), windowed(evening, { it }, revealAfter(evening, { it }, w2)).drop(5))
        val today = listOf(d(5, 19, 17), d(5, 19, 47), d(5, 20, 17), d(5, 20, 47), d(5, 21, 0), d(5, 21, 30), d(6, 6, 34), d(6, 7, 15), d(6, 7, 45))
        val w3 = RowWindow(anchor = d(5, 19, 17), after = 5) // up to 21:00
        assertTrue(laterReady(today, { it }, w3)) // today's last one, then tomorrow's: today is complete
        val next = revealAfter(today, { it }, w3)
        assertEquals(listOf(d(5, 21, 30)), windowed(today, { it }, next).drop(5)) // just today's last one
        assertEquals(listOf(d(6, 6, 34), d(6, 7, 15), d(6, 7, 45)), windowed(today, { it }, revealAfter(today, { it }, next)).drop(6))
    }
}
