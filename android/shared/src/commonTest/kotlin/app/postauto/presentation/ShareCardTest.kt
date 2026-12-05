package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.StopTime
import app.postauto.core.StrikeStatus
import app.postauto.core.plusMinutes
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareCardTest {
    private fun t(h: Int, m: Int, day: Int = 5) = LocalDateTime(2026, 12, day, h, m)
    private val words = ShareWords(
        ride = RideWords("Platform %1\$s", "Track %1\$s", "Change", "Walk", "Cancelled"),
        departures = "Departures",
        connections = "Connections",
        onTime = "on time",
        now = "now",
        departed = "departed",
        noLiveData = "no live data",
        strikeGuaranteed = "Guaranteed",
        strikeMayBeCancelled = "May be cancelled",
        platformChanged = "Platform %1\$s (instead of %2\$s)",
        trackChanged = "Track %1\$s (instead of %2\$s)",
        minutes = { "$it min" },
        duration = { if (it.hours == 0L) "${it.minutes} min" else "${it.hours} h ${it.minutes.toString().padStart(2, '0')}" },
        changes = { if (it == 0) "direct" else if (it == 1) "1 change" else "$it changes" },
        stops = { "$it stops" },
        date = { "Sat ${it.day}.${it.month.ordinal + 1}." },
    )

    private fun stop(name: String, arr: LocalDateTime?, dep: LocalDateTime?, platform: String? = null, delay: Long = 0) =
        StopTime(
            "it:$name", name, arr, arr?.takeIf { delay != 0L }?.plusMinutes(delay),
            dep, dep?.takeIf { delay != 0L }?.plusMinutes(delay), platform,
        )

    private val bozen = Station("it:1", "Bozen, Bahnhof")
    private val meran = Station("it:2", "Meran, Bahnhof")

    // ---- ride ----

    private val train = Leg(
        "R", Mode.TRAIN, "Meran",
        stop("Bozen, Bahnhof", null, t(7, 5), platform = "3", delay = 2),
        stop("Lana", t(7, 40), null),
        strike = StrikeStatus.GUARANTEED,
    )
    private val walk = Leg(null, Mode.WALK, "", stop("Lana", null, t(7, 40)), stop("Lana, Post", t(7, 44), null))
    private val bus = Leg("211", Mode.BUS, "Meran, Bahnhof", stop("Lana, Post", null, t(7, 47)), stop("Meran, Bahnhof", t(8, 5), null))

    private fun busStops(n: Int) = (0 until n).map { i ->
        stop("S$i", if (i == 0) null else t(7, 47 + i), if (i == n - 1) null else t(7, 47 + i))
    }

    @Test fun rideHeader() {
        val d = Details(null, null, listOf(train to emptyList(), walk to emptyList(), bus to emptyList()), loading = false)
        val c = assertNotNull(rideCard(d, live = true, notices = emptyList(), now = t(6, 50), w = words))
        assertEquals("Sat 5.12.", c.kicker)
        assertEquals("Bozen, Bahnhof → Meran, Bahnhof", c.title)
        assertEquals(ShareTime("07:05", "07:07"), c.departs)
        assertEquals(ShareTime("08:05"), c.arrives)
        assertEquals("1 h 00 · 1 change", c.subtitle)
        assertEquals(listOf("R", "211"), c.badges.map { it.line })
        assertEquals(listOf(ShareChip("Guaranteed", ShareTone.ON_TIME, boxed = true)), c.chips)
        assertEquals("06:50", c.stamp)
    }

    @Test fun rideRowsWithWalkAndChange() {
        val bus2 = bus.copy(from = stop("Lana", null, t(7, 45)))
        val d = Details(null, null, listOf(train to emptyList(), walk to emptyList(), bus to emptyList()), loading = false)
        val rows = assertNotNull(rideCard(d, live = false, notices = emptyList(), now = t(6, 50), w = words)).rows
        assertEquals(
            listOf("head R", "stop 07:05 Bozen, Bahnhof Track 3", "stop 07:40 Lana", "walk Walk · 4 min → Lana, Post", "head 211",
                "stop 07:47 Lana, Post", "stop 08:05 Meran, Bahnhof"),
            rows.map(::describe),
        )
        val changed = Details(null, null, listOf(train to emptyList(), bus2 to emptyList()), loading = false)
        val rows2 = assertNotNull(rideCard(changed, live = false, notices = emptyList(), now = t(6, 50), w = words)).rows
        assertEquals("change Change · 5 min", describe(rows2[3]))
    }

    @Test fun liveTimesOnlyWhenLiveOrTracked() {
        val d = Details(null, null, listOf(train to emptyList()), loading = false)
        val c = assertNotNull(rideCard(d, live = false, notices = emptyList(), now = t(6, 50), w = words))
        assertEquals(ShareTime("07:05"), c.departs)
        val stop = assertIs<ShareRow.Stop>(c.rows[1])
        assertNull(stop.time?.live)
    }

    @Test fun longRideFoldsItsStops() {
        val stops = busStops(8)
        val d = Details(null, null, listOf(bus to stops), loading = false)
        val rows = assertNotNull(rideCard(d, live = false, notices = emptyList(), now = t(6, 50), w = words)).rows
        assertEquals(listOf("head 211", "stop 07:47 S0", "skip 6 stops", "stop 07:54 S7"), rows.map(::describe))
        val first = assertIs<ShareRow.Stop>(rows[1])
        val last = assertIs<ShareRow.Stop>(rows[3])
        assertTrue(first.first && !first.last)
        assertTrue(last.last && !last.first)
    }

    @Test fun shortRideListsEveryStop() {
        val d = Details(null, null, listOf(bus to busStops(5)), loading = false)
        val rows = assertNotNull(rideCard(d, live = false, notices = emptyList(), now = t(6, 50), w = words)).rows
        assertEquals(listOf("head 211", "stop 07:47 S0", "stop 07:48 S1", "stop 07:49 S2", "stop 07:50 S3", "stop 07:51 S4"), rows.map(::describe))
    }

    @Test fun departureTakesItsPlatformAndHasNoChanges() {
        val dep = Departure(t(9, 0), t(9, 3), "201", Mode.BUS, "Meran", platform = "B", stationId = "it:1:10", tracked = true)
        val leg = Leg("201", Mode.BUS, "Meran", StopTime("it:1:10", "Dorf Tirol", null, null, t(9, 0), t(9, 3)), StopTime(null, "Meran", null, null, null, null))
        val stops = listOf(stop("Dorf Tirol", null, t(9, 0), delay = 3), stop("Meran", t(9, 20), null, delay = 3))
        val c = assertNotNull(rideCard(Details(leg, dep, listOf(leg to stops), loading = false), live = false, notices = emptyList(), now = t(8, 0), w = words))
        assertEquals("20 min", c.subtitle)
        assertEquals(ShareTime("09:00", "09:03"), c.departs)
        assertEquals(ShareTime("09:20", "09:23"), c.arrives)
        assertEquals("stop 09:00 Dorf Tirol Platform B", describe(c.rows[1]))
    }

    @Test fun cancelledRideAndNotice() {
        val cancelled = bus.copy(cancelled = true)
        val notice = Notice("Diversion", "…", listOf("211"))
        val d = Details(null, null, listOf(cancelled to emptyList()), loading = false)
        val c = assertNotNull(rideCard(d, live = true, notices = listOf(notice), now = t(6, 50), w = words))
        assertEquals(listOf("Cancelled", "⚠"), c.chips.map { it.text })
        assertEquals(ShareTime("07:47", null, cancelled = true), c.departs)
        val head = assertIs<ShareRow.LegHead>(c.rows[0])
        assertEquals(listOf("Cancelled", "⚠"), head.chips.map { it.text })
    }

    @Test fun nothingToDrawWithoutTimes() {
        assertNull(rideCard(Details(null, null, emptyList(), loading = true), live = false, notices = emptyList(), now = t(6, 50), w = words))
    }

    @Test fun stampHasTheDayWhenItIsAnotherOne() {
        val d = Details(null, null, listOf(bus to emptyList()), loading = false)
        assertEquals("Sat 4.12., 22:10", assertNotNull(rideCard(d, false, emptyList(), t(22, 10, day = 4), words)).stamp)
    }

    // ---- board ----

    private fun dep(h: Int, m: Int, line: String, dest: String, delay: Long? = null, day: Int = 5, cancelled: Boolean = false, platform: String? = null) =
        Departure(
            t(h, m, day), delay?.let { t(h, m, day).plusMinutes(it) }, line, Mode.BUS, dest, platform = platform, cancelled = cancelled,
            stationId = "it:1", tracked = delay != null,
        )

    private val board = UiState(
        from = bozen,
        source = Source.LIVE,
        departures = listOf(
            dep(6, 50, "201", "Meran"), // left before now
            dep(7, 5, "201", "Meran", delay = 3, platform = "B"),
            dep(7, 10, "211", "Lana", cancelled = true),
            dep(7, 20, "201", "Meran", delay = 0),
            dep(7, 30, "110", "Eppan", delay = -1),
        ),
    )

    @Test fun boardSkipsDepartedRowsAndCountsDown() {
        val c = assertNotNull(boardCard(board, t(7, 0), "Live · 07:00", words))
        assertEquals("Departures · Sat 5.12.", c.kicker)
        assertEquals("Bozen, Bahnhof", c.title)
        assertEquals("Live · 07:00", c.subtitle)
        assertEquals(emptyList(), c.badges)
        val rows = c.rows.map { assertIs<ShareRow.Departure>(it) }
        assertEquals(listOf("07:05", "07:10", "07:20", "07:30"), rows.map { it.time.planned })
        assertEquals(ShareTime("07:05", "07:08"), rows[0].time)
        assertEquals(listOf(ShareChip("+3", ShareTone.LATE), ShareChip("Platform B", ShareTone.MUTED)), rows[0].chips)
        assertEquals("8 min", rows[0].clock?.text)
        assertEquals(listOf(ShareChip("Cancelled", ShareTone.LATE)), rows[1].chips)
        assertTrue(rows[1].cancelled)
        assertNull(rows[1].clock?.text)
        assertEquals(listOf(ShareChip("on time", ShareTone.ON_TIME)), rows[2].chips)
        assertEquals(listOf(ShareChip("-1", ShareTone.ON_TIME)), rows[3].chips)
    }

    @Test fun boardRespectsTheLineFilterAndShowsItsLines() {
        val filtered = board.copy(lines = setOf(lineKey("201", "Meran")))
        val c = assertNotNull(boardCard(filtered, t(7, 0), null, words))
        assertEquals(listOf("07:05", "07:20"), c.rows.map { assertIs<ShareRow.Departure>(it).time.planned })
        assertEquals(listOf(ShareBadge("201", Mode.BUS, lineColorArgb("201", Mode.BUS))), c.badges)
        assertEquals(
            """
            Bozen, Bahnhof · Departures · Sat 5.12.
            07:05 (+3) 201 → Meran · Platform B
            07:20 201 → Meran
            """.trimIndent(),
            boardShareText(filtered, t(7, 0), words),
        )
    }

    @Test fun boardText() = assertEquals(
        """
        Bozen, Bahnhof · Departures · Sat 5.12.
        07:05 (+3) 201 → Meran · Platform B
        07:10 211 → Lana · Cancelled
        07:20 201 → Meran
        07:30 (-1) 110 → Eppan
        """.trimIndent(),
        boardShareText(board, t(7, 0), words),
    )

    @Test fun boardAtMostEightRowsAndDayHeaders() {
        val many = (0 until 12).map { i -> dep(23, 10 + i * 5 % 50, "201", "Meran", day = if (i < 2) 5 else 6) }
        val late = UiState(from = bozen, source = Source.OFFLINE, departures = many, window = RowWindow(after = 20))
        val c = assertNotNull(boardCard(late, t(23, 0), null, words))
        assertEquals(SHARE_BOARD_ROWS, c.rows.count { it is ShareRow.Departure })
        assertEquals(listOf("Sat 5.12.", "Sat 6.12."), c.rows.filterIsInstance<ShareRow.Day>().map { it.text })
        val text = boardShareText(late, t(23, 0), words).lines()
        assertEquals("Sat 6.12.", text[3]) // head, two rows on the 5th, then the 6th
        assertEquals(1 + SHARE_BOARD_ROWS + 1, text.size)
    }

    @Test fun boardTakesLoadedRowsBeyondTheScreenFromItsFirstRowOn() {
        val many = (0 until 12).map { i -> dep(8, i * 4, "201", "Meran") }
        // The screen shows rows 3 to 7 ("Earlier" not pressed: the window starts at the anchor).
        val s = UiState(from = bozen, source = Source.OFFLINE, departures = many, window = RowWindow(anchor = t(8, 12), after = 5))
        assertEquals("08:12", s.shownDepartures.first().planned.toString().substringAfter('T'))
        val shown = s.shareDepartures(t(8, 0))
        assertEquals(SHARE_BOARD_ROWS, shown.size)
        assertEquals(t(8, 12), shown.first().planned)
    }

    @Test fun boardOfAnEarlierTimeKeepsItsRows() {
        val past = board.copy(time = t(6, 0))
        val c = assertNotNull(boardCard(past, t(9, 0), null, words))
        assertEquals(5, c.rows.size)
        assertEquals("departed", assertIs<ShareRow.Departure>(c.rows[0]).clock?.text)
    }

    @Test fun nothingToShareWithoutRows() {
        assertFalse(UiState(from = bozen).canShareBoard)
        assertFalse(UiState().canShareBoard)
        assertFalse(board.copy(lines = setOf(lineKey("999", "X"))).canShareBoard)
        assertNull(boardCard(UiState(from = bozen), t(7, 0), null, words))
        assertEquals("", boardShareText(UiState(from = bozen), t(7, 0), words))
        assertTrue(board.canShareBoard)
    }

    // ---- connections ----

    private val connections = UiState(
        from = bozen,
        to = meran,
        source = Source.LIVE,
        connections = listOf(
            Connection(listOf(train.copy(strike = null, tracked = true), walk, bus)),
            Connection(listOf(bus.copy(from = stop("Bozen, Bahnhof", null, t(8, 0), delay = 4), to = stop("Meran, Bahnhof", t(8, 40), null), tracked = true))),
        ),
        notices = listOf(Notice("Diversion", "…", listOf("211"))),
    )

    @Test fun boardWithOnlyUntimedConnectionsIsNotShareable() {
        val untimed = connections.copy(
            connections = listOf(Connection(listOf(bus.copy(from = stop("Bozen, Bahnhof", null, null), to = stop("Meran, Bahnhof", null, null))))),
        )
        assertTrue(untimed.shownConnections.isNotEmpty())
        assertFalse(untimed.canShareBoard)
        assertNull(boardCard(untimed, t(7, 0), null, words))
        assertEquals("", boardShareText(untimed, t(7, 0), words))
    }

    @Test fun connectionRows() {
        val c = assertNotNull(boardCard(connections, t(7, 0), "Live · 07:00", words))
        assertEquals("Connections · Sat 5.12.", c.kicker)
        assertEquals("Bozen, Bahnhof → Meran, Bahnhof", c.title)
        val rows = c.rows.map { assertIs<ShareRow.Connection>(it) }
        assertEquals(ShareTime("07:05", "07:07"), rows[0].departs)
        assertEquals(ShareTime("08:05"), rows[0].arrives)
        assertEquals("1 h 00 · 1 change", rows[0].summary)
        assertEquals(listOf("R", "211"), rows[0].badges.map { it.line })
        assertEquals(listOf("⚠", "+2", "Track 3"), rows[0].chips.map { it.text })
        assertEquals("7 min", rows[0].clock?.text)
        assertEquals("40 min · direct", rows[1].summary)
        assertEquals(listOf("⚠", "+4"), rows[1].chips.map { it.text })
    }

    @Test fun connectionsText() = assertEquals(
        """
        Bozen, Bahnhof → Meran, Bahnhof · Connections · Sat 5.12.
        07:05 (+2) → 08:05 · 1 h 00 · 1 change · R, 211 · ⚠
        08:00 (+4) → 08:40 · 40 min · direct · 211 · ⚠
        """.trimIndent(),
        boardShareText(connections, t(7, 0), words),
    )

    @Test fun atMostFiveConnections() {
        val many = (0 until 9).map { i ->
            Connection(listOf(bus.copy(from = stop("Bozen, Bahnhof", null, t(8, i * 5)), to = stop("Meran, Bahnhof", t(9, i * 5), null))))
        }
        val s = connections.copy(connections = many, window = RowWindow(after = 20), notices = emptyList())
        assertEquals(SHARE_CONNECTION_ROWS, assertNotNull(boardCard(s, t(7, 0), null, words)).rows.size)
        assertEquals(1 + SHARE_CONNECTION_ROWS, boardShareText(s, t(7, 0), words).lines().size)
    }

    private fun describe(r: ShareRow): String = when (r) {
        is ShareRow.LegHead -> "head " + r.badge.line
        is ShareRow.Stop -> listOfNotNull("stop", r.time?.planned, r.name, r.detail?.text).joinToString(" ")
        is ShareRow.Skipped -> "skip " + r.text
        is ShareRow.Between -> (if (r.walk) "walk " else "change ") + r.text
        is ShareRow.Day -> "day " + r.text
        is ShareRow.Departure -> "dep " + r.time.planned
        is ShareRow.Connection -> "con " + r.departs.planned
    }
}
