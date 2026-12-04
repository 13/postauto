package app.postauto.presentation

import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
