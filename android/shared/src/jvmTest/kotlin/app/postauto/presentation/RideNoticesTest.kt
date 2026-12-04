package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.EfaParser
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.StopTime
import app.postauto.core.Strike
import app.postauto.core.StrikeStatus
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RideNoticesTest {
    private fun res(name: String) = javaClass.getResource("/efa/$name")!!.readText()

    private val t = LocalDateTime(2026, 12, 4, 10, 0)
    private val strike = Notice(
        "Streik am Freitag, 4. Dezember",
        "Streik von 00:00 bis 24:00 Uhr.\nGarantiert sind die Fahrten zwischen 6 und 9 Uhr sowie zwischen 12 und 15 Uhr.",
        listOf("201"),
    )
    private val diversion = Notice("Umleitung", "Linie 4 fährt über die Romstraße", listOf("4"))
    private val tomorrow = Notice("Baustelle", "Ab morgen", listOf("4"), validity = listOf(LocalDateTime(2026, 12, 5, 0, 0) to null))

    private fun dep(line: String) = Departure(t, null, line, Mode.BUS, "Meran", stationId = "it:1")

    private fun leg(line: String?, mode: Mode = Mode.BUS) =
        Leg(line, mode, "x", StopTime("a", "A", null, null, t, null), StopTime("b", "B", t, null, null, null))

    @Test fun warningMarkOpensTheRidesNotices() {
        val s = UiState(notices = listOf(strike, diversion, tomorrow))
        assertEquals(listOf(diversion), s.departureNotices(dep("4")), "not tomorrow's")
        assertEquals(listOf(strike), s.departureNotices(dep("201")))
        assertEquals(listOf(strike, diversion), s.connectionNotices(Connection(listOf(leg("201"), leg(null, Mode.WALK), leg("4")))))
    }

    @Test fun strikeChipPutsTheStrikeNoticeFirst() {
        val s = UiState(notices = listOf(diversion, strike))
        val chip = StrikeStatus.MAY_BE_CANCELLED
        assertEquals(listOf(strike), s.departureNotices(dep("201").copy(strike = chip)))
        // The chip of a ride the strike notice was not attached to: still the board's strike notice, then its own.
        assertEquals(listOf(strike, diversion), s.departureNotices(dep("4").copy(strike = chip)))
        assertEquals(listOf(diversion), UiState(notices = listOf(diversion)).departureNotices(dep("4").copy(strike = chip)))
        assertEquals(listOf(strike), rideNotices(s.notices, listOf(leg("201")), strike = true))
    }

    @Test fun guaranteedHoursAreHighlighted() {
        val n = noticeText(strike)
        val marked = n.highlights.map { n.text.substring(it.start, it.end) }
        assertEquals(listOf("zwischen 6 und 9 Uhr", "zwischen 12 und 15 Uhr"), marked)
        assertTrue(noticeText(diversion).highlights.isEmpty())
    }

    @Test fun realNoticesHighlightTheirBands() {
        for (file in listOf("dm_meran_strike.json", "dm_meran_strike_it.json", "dm_meran_strike_en.json")) {
            val n = EfaParser.parseDepartureResponse(res(file), "it:22021:2014").notices.single()
            val text = noticeText(n)
            assertEquals(2, text.highlights.size, "$file: ${text.text}")
            text.highlights.forEach { h -> assertTrue(Regex("""\d""").containsMatchIn(text.text.substring(h.start, h.end)), file) }
            assertEquals(Strike.bands(n.text)!!.size, text.highlights.size)
        }
    }
}
