package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.Strike
import app.postauto.core.marks

/*
 * What a tapped ⚠ or strike chip opens: the notices behind it, in full.
 */

/** A part of a notice's text to emphasise: [start] inclusive, [end] exclusive (string indices, UTF-16 as on iOS). */
data class TextSpan(val start: Int, val end: Int)

/** One notice as the sheet shows it: [highlights] mark the guaranteed hours of a strike notice. */
data class NoticeText(val title: String, val text: String, val lines: List<String>, val highlights: List<TextSpan>)

fun noticeText(n: Notice): NoticeText {
    // The text without a repeated title, as the board's card shows it.
    val text = if (n.text == n.title) "" else n.text
    val spans = if (Strike.isStrike(n)) Strike.guaranteeRanges(text).map { TextSpan(it.first, it.last + 1) } else emptyList()
    return NoticeText(n.title, text, n.lines, spans)
}

/**
 * The notices of a ride: those that mark it ([marks], as the ⚠ does). With [strike] (the ride shows a strike chip)
 * the strike notices come first: those among them, or — when none of them is one (the chip comes from a strike
 * notice of the board) — every strike notice of the board.
 */
fun rideNotices(notices: List<Notice>, rides: List<Leg>, strike: Boolean = false): List<Notice> {
    val marking = notices.filter { n -> rides.any { it.mode != Mode.WALK && n.marks(it.line, it.from.depPlanned ?: it.from.arrPlanned) } }
    if (!strike) return marking
    val strikes = marking.filter(Strike::isStrike).ifEmpty { notices.filter(Strike::isStrike) }
    return (strikes + marking).distinct()
}

/** The notices behind a departure row's ⚠ and strike chip (one button). */
fun UiState.departureNotices(d: Departure): List<Notice> = rideNotices(notices, listOf(d.asLeg()), strike = d.strike != null)

/** The notices behind a connection row's ⚠ and strike chip (one button). */
fun UiState.connectionNotices(c: Connection): List<Notice> = rideNotices(notices, c.legs, strike = c.strike != null)

private fun Departure.asLeg() = Leg(
    line, mode, destination,
    app.postauto.core.StopTime(stationId, "", null, null, planned, estimated),
    app.postauto.core.StopTime(null, destination, null, null, null, null),
)
