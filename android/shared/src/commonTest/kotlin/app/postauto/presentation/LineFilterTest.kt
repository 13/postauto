package app.postauto.presentation

import app.postauto.core.Departure
import app.postauto.core.Mode
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class LineFilterTest {
    private fun dep(m: Int, line: String, dest: String, mode: Mode = Mode.BUS) =
        Departure(LocalDateTime(2026, 12, 3, 10, m), null, line, mode, dest, stationId = "s")

    private val board = listOf(
        dep(0, "201", "Meran"), dep(5, "10A", "Bozen"), dep(10, "201", "Bozen"), dep(15, "R", "Brenner", Mode.TRAIN),
        dep(20, "201", "Meran"), dep(25, "14", "Bozen"),
    )

    @Test fun emptyFilterShowsAll() {
        assertEquals(board, filterDepartures(board, emptySet()))
    }

    @Test fun filterKeepsLineAndDirection() {
        val shown = filterDepartures(board, setOf(lineKey("201", "Meran"), lineKey("R", "Brenner")))
        assertEquals(listOf(0, 15, 20), shown.map { it.planned.minute })
    }

    @Test fun liveFilterKeyMatchesOfflineDeparture() {
        val d = dep(0, "201", "Meran, Bahnhof Meran Untermais")
        assertEquals(1, filterDepartures(listOf(d), setOf(lineKey("201", "Bahnhof Untermais"))).size)
    }

    @Test fun offlineFilterKeyMatchesLiveDeparture() {
        val d = dep(0, "201", "Bahnhof Untermais")
        assertEquals(1, filterDepartures(listOf(d), setOf(lineKey("201", "Meran, Bahnhof Meran Untermais"))).size)
    }

    @Test fun fallbackMatchIsTokenSubsetNotPrefix() {
        val deps = listOf(dep(0, "10A", "Bozen, Waltherplatz"), dep(5, "10A", "Bahnhof Bozen"))
        val shown = filterDepartures(deps, setOf(lineKey("10A", "Bozen, Bahnhof")))
        assertEquals(listOf(5), shown.map { it.planned.minute })
    }

    @Test fun otherLineSameDestinationNotMatched() {
        val d = dep(0, "211", "Bahnhof Untermais")
        assertEquals(0, filterDepartures(listOf(d), setOf(lineKey("201", "Bahnhof Untermais"))).size)
    }

    @Test fun ambiguousFallbackMatchesNothing() {
        val deps = listOf(dep(0, "10A", "Bozen, Bahnhof"), dep(5, "10A", "Bozen, Waltherplatz"))
        assertEquals(0, filterDepartures(deps, setOf(lineKey("10A", "Bozen"))).size)
    }

    @Test fun exactMatchDisablesFallback() {
        val deps = listOf(dep(0, "201", "Bozen"), dep(5, "201", "Bozen, Bahnhof"))
        assertEquals(listOf(0), filterDepartures(deps, setOf(lineKey("201", "Bozen"))).map { it.planned.minute })
    }

    @Test fun bestFallbackWins() {
        val deps = listOf(dep(0, "201", "Meran, Bahnhof Meran Untermais"), dep(5, "201", "Meran, Untermais"))
        val shown = filterDepartures(deps, setOf(lineKey("201", "Bahnhof Untermais")))
        assertEquals(listOf(0), shown.map { it.planned.minute })
    }

    @Test fun destinationMatchesRejectsEmptyWords() {
        assertEquals(false, destinationMatches("", "Bozen"))
        assertEquals(false, destinationMatches(", -", "Bozen"))
        assertEquals(true, destinationMatches("Bozen", "Bozen, Bahnhof"))
    }

    @Test fun chipsOnePerLineAndDirectionSortedByLine() {
        val chips = lineChips(board, setOf(lineKey("201", "Bozen")))
        assertEquals(
            listOf("14|Bozen", "201|Bozen", "201|Meran", "10A|Bozen", "R|Brenner"),
            chips.map { it.key },
        )
        assertEquals(listOf(false, true, false, false, false), chips.map { it.selected })
        assertEquals(Mode.TRAIN, chips.last().mode)
    }

    @Test fun selectedLineWithoutRowsKeepsItsChip() {
        val chips = lineChips(board.take(1), setOf(lineKey("300", "Lana")))
        assertEquals(listOf("201|Meran", "300|Lana"), chips.map { it.key })
        val gone = chips.last()
        assertEquals("300", gone.line)
        assertEquals("Lana", gone.destination)
        assertEquals(true, gone.selected)
        assertEquals(emptyList(), filterDepartures(board.take(1), setOf(gone.key)))
    }

    @Test fun keyWithSeparatorInDestinationRoundTrips() {
        val chip = lineChips(emptyList(), setOf(lineKey("5", "A|B"))).single()
        assertEquals("5", chip.line)
        assertEquals("A|B", chip.destination)
    }
}
