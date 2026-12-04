package app.postauto.core

import app.postauto.presentation.UiState
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A notice marks a ride only when it applies at the ride's time. Real data of 4 December 2026: Meran Theaterplatz's board (it:22021:2014)
 * from 23:00 runs into the 5th; EFA attached the strike notice (info id "sta-ddip-2026-4571730-2026-4571731") only to
 * the rows of the 4th, and GTFS-RT alert 2026-4571730 is active 4 Dec 00:00 – 23:58.
 */
class NoticeValidityTest {
    private fun res(name: String) = javaClass.getResource(name)!!.readText()

    private val board = EfaParser.parseDepartureResponse(res("/efa/dm_meran_strike_midnight.json"), "it:22021:2014")
    private val alerts = GtfsRtParser.alerts(res("/gtfsrt/alerts_strike.json")).items
    private val dec4 = LocalDate(2026, 12, 4)
    private val dec5 = LocalDate(2026, 12, 5)
    private fun at(day: LocalDate, h: Int, m: Int = 0) = LocalDateTime(day, LocalTime(h, m))

    @Test fun infoIdNamesTheAlerts() {
        assertEquals(listOf("2026-4571730", "2026-4571731"), alertIdsOf("sta-ddip-2026-4571730-2026-4571731"))
        assertEquals(emptyList<String>(), alertIdsOf(null))
        assertEquals(emptyList<String>(), alertIdsOf("abc"))
        val n = board.notices.single()
        assertEquals(listOf("2026-4571730", "2026-4571731"), n.alertIds)
        assertNull(n.validity) // EFA itself says nothing about it
    }

    @Test fun alertPeriodDecides() {
        val n = board.notices.single().withValidity(alerts, dec4)
        assertEquals(listOf(at(dec4, 0, 0) to at(dec4, 23, 58)), n.validity)
        assertTrue(n.marks("201", at(dec4, 23, 5)))
        assertFalse(n.marks("201", at(dec5, 1, 13)), "tomorrow's bus of the same line: no ⚠")
        assertFalse(n.marks("211", at(dec4, 12, 0)), "a line it was not attached to")
    }

    @Test fun dateInTheTextWithoutTheAlert() {
        // The alert is not stored (yet): "Streik am Freitag, 4. Dezember" gives the whole 4th.
        val n = board.notices.single().withValidity(emptyList(), dec4)
        assertEquals(listOf(at(dec4, 0, 0) to at(dec5, 0, 0)), n.validity)
        assertTrue(n.activeAt(at(dec4, 23, 59)))
        assertFalse(n.activeAt(at(dec5, 0, 0)))
    }

    @Test fun dateRangeCoversTheDaysBetween() {
        val n = Notice("Baustelle", "Vom 1. Dezember bis 20. Dezember wird die Haltestelle verlegt.", listOf("1")).withValidity(emptyList(), dec4)
        assertTrue(n.activeAt(at(dec5, 8)))
        assertFalse(n.activeAt(at(LocalDate(2026, 12, 21), 8)))
    }

    @Test fun unknownValidityKeepsMarking() {
        val n = Notice("Umleitung", "Linie 1 fährt eine Umleitung.", listOf("1")).withValidity(alerts, dec4)
        assertNull(n.validity)
        assertTrue(n.marks("1", at(dec5, 8)))
        assertTrue(n.activeDuring(at(dec5, 8), at(dec5, 9)))
    }

    @Test fun alertWithoutPeriodIsAlwaysActive() {
        val a = alerts.first { it.id == "2026-4571730" }.copy(periods = emptyList())
        val n = Notice("x", "y", listOf("1"), listOf(a.id)).withValidity(listOf(a), dec4)
        assertTrue(n.activeAt(at(LocalDate(2030, 1, 1), 0)))
    }

    @Test fun strikeBadgeOnlyWhileTheAlertIsActive() {
        val n = board.notices.single().withValidity(alerts, dec4)
        val rule = Strike.rule(n, dec4)!!
        assertTrue(rule.covers(at(dec4, 23, 5)))
        assertFalse(rule.covers(at(dec4, 23, 59)), "after the alert's end")
        assertFalse(rule.covers(at(dec5, 7, 0)))
    }

    @Test fun boardMarksAndBannerFollowTheRowsTimes() {
        val notices = board.notices.map { it.withValidity(alerts, dec4) }
        val s = UiState(from = Station("it:22021:2014", "Meran"), departures = board.items, notices = notices, source = Source.LIVE, fetchedAt = at(dec4, 23, 0))
        val marked = board.items.filter { s.departureNotice(it) }.map { it.line to it.planned }
        assertEquals(listOf("201" to at(dec4, 23, 5), "201" to at(dec4, 23, 7)), marked)
        assertEquals(1, s.shownNotices.size)
        // Tomorrow's rows only (a board for the 5th): no ⚠ and no banner.
        val tomorrow = s.copy(departures = board.items.filter { it.planned.date == dec5 })
        assertTrue(tomorrow.departures.isNotEmpty())
        assertTrue(tomorrow.departures.none { tomorrow.departureNotice(it) })
        assertEquals(emptyList<Notice>(), tomorrow.shownNotices)
    }
}
