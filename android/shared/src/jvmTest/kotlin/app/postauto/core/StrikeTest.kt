package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StrikeTest {
    private fun res(name: String) = javaClass.getResource("/efa/$name")!!.readText()

    private val dec4 = LocalDate(2026, 12, 4)
    private fun at(h: Int, m: Int = 0, day: LocalDate = dec4) = LocalDateTime(day, kotlinx.datetime.LocalTime(h, m))

    private val sixToNineTwelveToFifteen = listOf(StrikeBand(6 * 60, 9 * 60), StrikeBand(12 * 60, 15 * 60))

    /** The notice of today's strike (4 December 2026) as EFA sends it, in the three request languages. */
    private fun notice(file: String): Notice = EfaParser.parseDepartureResponse(res(file), "it:22021:2014").notices.single()

    // ------------------------------------------------------------ the real notices

    @Test fun realNoticesInAllLanguages() {
        for (file in listOf("dm_meran_strike.json", "dm_meran_strike_it.json", "dm_meran_strike_en.json")) {
            val n = notice(file)
            assertTrue(Strike.isStrike(n), file)
            assertEquals(sixToNineTwelveToFifteen, Strike.bands(n.text), file)
            val rule = Strike.rule(n, shownOn = LocalDate(2026, 12, 3))
            assertNotNull(rule, file)
            rule!!
            assertEquals(setOf(dec4), rule.days, "$file: the date in the notice, not the board's")
            assertEquals(0 to 24 * 60, rule.from to rule.to, "$file: 00:00–24:00")
            assertEquals(sixToNineTwelveToFifteen, rule.bands, file)
        }
    }

    @Test fun realBoardIsClassifiedByDepartureWhenTripUnknown() {
        val live = EfaParser.parseDepartureResponse(res("dm_meran_strike.json"), "it:22021:2014")
        val rules = Strike.rules(live.notices, dec4)
        assertEquals(setOf("1", "5", "4", "201"), rules.single().lines)
        // 15:00–15:08: the second band ends at 15:00 (exclusive).
        val s = live.items.map { Strike.status(rules, it.line, it.cancelled, it.planned) { null } }
        assertEquals(List(4) { StrikeStatus.MAY_BE_CANCELLED }, s)
        val it = EfaParser.parseDepartureResponse(res("dm_meran_strike_it.json"), "it:22021:2014")
        val itRules = Strike.rules(it.notices, dec4)
        // 13:59 and 14:08: inside 12–15.
        assertEquals(
            List(2) { StrikeStatus.GUARANTEED },
            it.items.map { d -> Strike.status(itRules, d.line, d.cancelled, d.planned) { null } },
        )
    }

    @Test fun otherNoticesAreNoStrike() {
        val notices = EfaParser.notices(res("dm_bozen_notices.json"))
        assertTrue(notices.isNotEmpty())
        assertTrue(Strike.rules(notices, dec4).isEmpty())
    }

    // ------------------------------------------------------------ detection

    @Test fun strikeWords() {
        assertTrue(Strike.isStrike(Notice("Streik", "", listOf("1"))))
        assertTrue(Strike.isStrike(Notice("Avviso", "Sciopero nazionale", listOf("1"))))
        assertTrue(Strike.isStrike(Notice("SCIOP. 4/12", "", listOf("1"))))
        assertTrue(Strike.isStrike(Notice("Strike on Friday", "", listOf("1"))))
        assertTrue(Strike.isStrike(Notice("Warnstreik", "", listOf("1"))))
        assertFalse(Strike.isStrike(Notice("Umleitung Linie 201", "Wegen Bauarbeiten zwischen 6 und 9 Uhr gewährleistet", listOf("201"))))
    }

    @Test fun noRuleWithoutStrikeWordLinesOrBands() {
        val text = "Der Mindestdienst zwischen 6 und 9 Uhr ist gewährleistet."
        assertNull(Strike.rule(Notice("Umleitung", text, listOf("1")), dec4))
        assertNull(Strike.rule(Notice("Streik", text, emptyList()), dec4), "attached to no line")
        assertNull(Strike.rule(Notice("Streik", "Es kann zu Ausfällen kommen.", listOf("1")), dec4), "no bands: no badge")
        // GTFS-RT service alert: header only.
        assertNull(Strike.rule(Notice("Streik/Sciopero/Strike", "", listOf("1")), dec4))
    }

    // ------------------------------------------------------------ bands

    @Test fun germanBands() {
        assertEquals(sixToNineTwelveToFifteen, Strike.bands("Der Mindestdienst zwischen 6 und 9 Uhr sowie zwischen 12 und 15 Uhr ist gewährleistet."))
        assertEquals(sixToNineTwelveToFifteen, Strike.bands("Garantiert sind die Fahrten zwischen 6 Uhr und 9 Uhr und zwischen 12 Uhr und 15 Uhr."))
        assertEquals(
            listOf(StrikeBand(5 * 60 + 30, 8 * 60 + 30)),
            Strike.bands("Gewährleistet ist der Dienst zwischen 05:30 und 08.30 Uhr."),
        )
    }

    @Test fun italianBands() {
        assertEquals(
            sixToNineTwelveToFifteen,
            Strike.bands("Saranno in vigore le consuete fasce orarie di garanzia dalle ore 06:00 alle ore 09:00 e dalle ore 12:00 alle ore 15:00."),
        )
        assertEquals(sixToNineTwelveToFifteen, Strike.bands("Servizio minimo garantito dalle 6 alle 9 e dalle 12 alle 15."))
        assertEquals(sixToNineTwelveToFifteen, Strike.bands("Le corse sono garantite tra le ore 6:00 e le ore 9:00 e tra le 12 e le 15."))
    }

    @Test fun englishBands() {
        assertEquals(
            sixToNineTwelveToFifteen,
            Strike.bands("The minimum service between 6:00 and 9:00 and between 12:00 and 15:00 is guaranteed."),
        )
        assertEquals(listOf(StrikeBand(6 * 60, 9 * 60)), Strike.bands("Services between 6 and 9 are guaranteed."))
    }

    @Test fun bandsOnlyFromTheGuaranteeSentence() {
        // The strike hours ("von 00:00 bis 24:00", "dalle ore 00:00 alle ore 24:00") are no band.
        val de = "Streik zwischen 0 und 24 Uhr.\nDer Mindestdienst zwischen 6 und 9 Uhr ist gewährleistet."
        assertEquals(listOf(StrikeBand(6 * 60, 9 * 60)), Strike.bands(de))
        assertEquals(
            listOf(StrikeBand(12 * 60, 15 * 60)),
            Strike.bands("Sciopero dalle ore 00:00 alle ore 24:00. Fasce di garanzia dalle ore 12:00 alle ore 15:00."),
        )
        assertNull(Strike.bands("Streik zwischen 6 und 9 Uhr."), "no guarantee sentence")
    }

    @Test fun implausibleBandsGiveNone() {
        assertNull(Strike.bands("Mindestdienst zwischen 9 und 6 Uhr gewährleistet."), "start after end")
        assertNull(Strike.bands("Mindestdienst zwischen 6 und 25 Uhr gewährleistet."), "hour 25")
        assertNull(Strike.bands("Mindestdienst zwischen 6:75 und 9 Uhr gewährleistet."), "minute 75")
        assertNull(Strike.bands("Mindestdienst zwischen 0 und 24 Uhr gewährleistet."), "the whole day")
        assertNull(Strike.bands("Mindestdienst zwischen 6 und 10 Uhr sowie zwischen 9 und 15 Uhr gewährleistet."), "overlap")
        assertNull(
            Strike.bands("Mindestdienst zwischen 1 und 2, zwischen 3 und 4, zwischen 5 und 6 sowie zwischen 7 und 8 Uhr gewährleistet."),
            "more than three",
        )
        assertNull(Strike.bands("Der Mindestdienst ist gewährleistet."), "no times")
        assertEquals(
            listOf(StrikeBand(60, 120), StrikeBand(180, 240), StrikeBand(300, 360)),
            Strike.bands("Mindestdienst zwischen 1 und 2, zwischen 3 und 4 sowie zwischen 5 und 6 Uhr gewährleistet."),
        )
        assertEquals(listOf(StrikeBand(18 * 60, 24 * 60)), Strike.bands("Mindestdienst zwischen 18 und 24 Uhr gewährleistet."))
    }

    @Test fun sentencesKeepDatesAndAbbreviations() {
        assertEquals(
            listOf("Für Freitag, 4. Dezember ist Streik.", "Alle Kursfahrten, die vor 9 Uhr bzw. 15 Uhr beginnen, fahren."),
            Strike.sentences("Für Freitag, 4. Dezember ist Streik. Alle Kursfahrten, die vor 9 Uhr bzw. 15 Uhr beginnen, fahren."),
        )
    }

    // ------------------------------------------------------------ dates and hours

    @Test fun dates() {
        val near = LocalDate(2026, 12, 1)
        assertEquals(setOf(dec4), Strike.dates("24-stündiger Streik am Freitag, 4. Dezember", near))
        assertEquals(setOf(dec4), Strike.dates("Sciopero di 24 ore venerdì 4 dicembre", near))
        assertEquals(setOf(dec4), Strike.dates("24-hour strike on Friday, 4 December", near))
        assertEquals(setOf(dec4), Strike.dates("Strike on December 4th", near))
        assertEquals(setOf(LocalDate(2027, 1, 8)), Strike.dates("Streik am 8. Jänner", near), "the nearest year")
        assertEquals(setOf(LocalDate(2025, 12, 30)), Strike.dates("Streik am 30. Dezember", LocalDate(2026, 1, 2)))
        assertEquals(setOf(LocalDate(2027, 3, 1)), Strike.dates("Streik am 1. März 2027", near))
        assertEquals(emptySet<LocalDate>(), Strike.dates("Line 6 may be cancelled", near), "\"may\" is no month")
        assertEquals(emptySet<LocalDate>(), Strike.dates("Streik am 31. Februar", near))
    }

    @Test fun ruleWithoutDateIsForTheShownDay() {
        val n = Notice("Streik", "Der Mindestdienst zwischen 6 und 9 Uhr ist gewährleistet.", listOf("1"))
        val r = Strike.rule(n, dec4)!!
        assertEquals(setOf(dec4), r.days)
        assertEquals(0 to 24 * 60, r.from to r.to)
    }

    @Test fun strikeHours() {
        val n = Notice(
            "Streik am 4. Dezember",
            "Streik von 5 bis 17 Uhr. Der Mindestdienst zwischen 6 und 9 Uhr sowie zwischen 12 und 15 Uhr ist gewährleistet.",
            listOf("1"),
        )
        val r = Strike.rule(n, dec4)!!
        assertEquals(5 * 60 to 17 * 60, r.from to r.to)
        val rules = listOf(r)
        assertNull(Strike.status(rules, "1", false, at(4, 59)) { null }, "before the strike")
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "1", false, at(16, 59)) { null })
        assertNull(Strike.status(rules, "1", false, at(17, 0)) { null }, "after the strike")
        // Hours that do not hold the bands are not trusted: the whole day.
        val odd = Strike.rule(n.copy(text = "Streik von 7 bis 8 Uhr. Der Mindestdienst zwischen 6 und 9 Uhr ist gewährleistet."), dec4)!!
        assertEquals(0 to 24 * 60, odd.from to odd.to)
    }

    // ------------------------------------------------------------ classification

    private val rules = listOf(StrikeRule(setOf("1", "201"), setOf(dec4), 0, 24 * 60, sixToNineTwelveToFifteen))

    @Test fun tripStartDecides() {
        // Leaves here at 9:20, but its trip started at 8:50: guaranteed to the final stop.
        assertEquals(StrikeStatus.GUARANTEED, Strike.status(rules, "201", false, at(9, 20)) { at(8, 50) })
        // Leaves here at 6:10, but its trip started at 5:50: not part of the minimum service.
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "201", false, at(6, 10)) { at(5, 50) })
        assertEquals(StrikeStatus.GUARANTEED, Strike.status(rules, "201", false, at(6, 0)) { at(6, 0) }, "band start inclusive")
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "201", false, at(9, 5)) { at(9, 0) }, "band end exclusive")
        // A trip that started the evening before is not in today's band.
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "201", false, at(0, 10)) { at(23, 50, LocalDate(2026, 12, 3)) })
    }

    @Test fun departureStandsInForUnknownTrip() {
        assertEquals(StrikeStatus.GUARANTEED, Strike.status(rules, "1", false, at(8, 59)) { null })
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "1", false, at(9, 0)) { null })
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "1", false, at(10, 30)) { null })
        assertEquals(StrikeStatus.GUARANTEED, Strike.status(rules, "1", false, at(14, 0)) { null })
        // A trip start after the departure is a wrong match: ignored.
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules, "1", false, at(10, 0)) { at(12, 0) })
    }

    @Test fun noBadge() {
        var asked = false
        val start = { asked = true; at(7, 0) }
        assertNull(Strike.status(rules, "1", cancelled = true, departs = at(7, 0), tripStart = start), "cancelled")
        assertNull(Strike.status(rules, "300", false, at(7, 0), start), "line without the notice")
        assertNull(Strike.status(rules, null, false, at(7, 0), start), "walk")
        assertNull(Strike.status(rules, "1", false, at(7, 0, LocalDate(2026, 12, 5)), start), "another day")
        assertNull(Strike.status(emptyList(), "1", false, at(7, 0), start))
        assertFalse(asked, "trip start only looked up when needed")
    }

    @Test fun everyApplyingRuleMustGuarantee() {
        val other = StrikeRule(setOf("1"), setOf(dec4), 0, 24 * 60, listOf(StrikeBand(7 * 60, 8 * 60)))
        assertEquals(StrikeStatus.GUARANTEED, Strike.status(rules + other, "1", false, at(7, 30)) { null })
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Strike.status(rules + other, "1", false, at(6, 30)) { null })
    }

    @Test fun connectionBadge() {
        fun leg(line: String?, mode: Mode, s: StrikeStatus?, cancelled: Boolean = false) =
            Leg(line, mode, "X", StopTime("a", "A", null, null, at(7), null), StopTime("b", "B", at(8), null, null, null), cancelled = cancelled, strike = s)
        val walk = leg(null, Mode.WALK, null)
        val g = leg("1", Mode.BUS, StrikeStatus.GUARANTEED)
        val m = leg("201", Mode.BUS, StrikeStatus.MAY_BE_CANCELLED)
        val train = leg("R", Mode.TRAIN, null)
        assertEquals(StrikeStatus.GUARANTEED, Connection(listOf(walk, g, train)).strike)
        assertEquals(StrikeStatus.MAY_BE_CANCELLED, Connection(listOf(g, walk, m)).strike)
        assertNull(Connection(listOf(walk, train)).strike)
        assertNull(Connection(listOf(g, leg("2", Mode.BUS, null, cancelled = true))).strike, "cancelled")
    }
}
