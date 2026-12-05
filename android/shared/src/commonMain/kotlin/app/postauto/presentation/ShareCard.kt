package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.Source
import app.postauto.core.StrikeStatus
import app.postauto.core.between
import app.postauto.core.hm
import app.postauto.core.noticeMarks
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/*
 * The shared picture of a ride, a departure board or a connection list ("Share" as an image), as plain values with
 * the words already filled in. Each app only draws it (Android: Canvas, iOS: SwiftUI), always in light colours: the
 * image is looked at in other apps (chats), whose background the sender does not know.
 */

/**
 * Localized words of the share image and the board texts. [ride] fills the ride text; counts, durations and dates
 * come from the platform ([minutes] "5 min", [duration] "1 h 05", [changes] "direct" / "2 changes", [stops] "12 stops",
 * [date] "Sat, Dec 5"). Templates use `%1$s` (or `%1$@`).
 */
class ShareWords(
    val ride: RideWords,
    val departures: String,
    val connections: String,
    val onTime: String,
    val now: String,
    val departed: String,
    val noLiveData: String,
    val strikeGuaranteed: String,
    val strikeMayBeCancelled: String,
    /** "Platform %1$s (instead of %2$s)". */
    val platformChanged: String,
    val trackChanged: String,
    val minutes: (Int) -> String,
    val duration: (DurationParts) -> String,
    val changes: (Int) -> String,
    val stops: (Int) -> String,
    val date: (LocalDate) -> String,
)

/**
 * How a text of the image is coloured: [LATE] the warning colour of delays, [ON_TIME] green, [MUTED] grey, [ACCENT]
 * the app's colour (a countdown).
 */
enum class ShareTone { NORMAL, MUTED, LATE, ON_TIME, ACCENT }

/** A small text beside a row or the header: a delay, "Cancelled", a strike chip ([boxed]), ⚠, a platform. */
data class ShareChip(val text: String, val tone: ShareTone, val boxed: Boolean = false)

/** A line badge: [line] (none: just the mode's symbol) on the line's colour [argb] (0xAARRGGBB, see [lineColorArgb]). */
data class ShareBadge(val line: String?, val mode: Mode, val argb: Long)

/**
 * A time: [planned] ("07:05"); [live] the live time when it differs (drawn in the warning colour above the struck-out
 * planned time); [cancelled] strikes it out.
 */
data class ShareTime(val planned: String, val live: String? = null, val cancelled: Boolean = false)

sealed interface ShareRow {
    /** A ride's head: badge, where it goes, its chips (strike, cancelled, ⚠). */
    data class LegHead(val badge: ShareBadge, val direction: String, val chips: List<ShareChip>) : ShareRow

    /**
     * A stop on a ride's line ([argb]): [first] and [last] are the ends of the line (an open circle, the name in bold),
     * [detail] its platform.
     */
    data class Stop(
        val time: ShareTime?,
        val name: String,
        val detail: ShareChip?,
        val first: Boolean,
        val last: Boolean,
        val argb: Long,
    ) : ShareRow

    /** Stops left out between two stops: "12 stops", drawn on the dotted line. */
    data class Skipped(val text: String, val argb: Long) : ShareRow

    /** Between rides: "Change · 5 min" or ([walk]) "Walk · 4 min → Lana, Post". */
    data class Between(val text: String, val walk: Boolean) : ShareRow

    /** A day header where the rows go on to another day. */
    data class Day(val text: String) : ShareRow

    /** A row of a departure board; [clock] "5 min" / "now" (accent) or "departed" (muted) at its end. */
    data class Departure(
        val time: ShareTime,
        val badge: ShareBadge,
        val destination: String,
        val cancelled: Boolean,
        val chips: List<ShareChip>,
        val clock: ShareChip?,
    ) : ShareRow

    /** A row of a connection list: times, "1 h 05 · 1 change", the rides' badges and chips. */
    data class Connection(
        val departs: ShareTime,
        val arrives: ShareTime,
        val summary: String,
        val badges: List<ShareBadge>,
        val chips: List<ShareChip>,
        val clock: ShareChip?,
    ) : ShareRow
}

/**
 * The whole image: [kicker] (what and which day) above the [departs] → [arrives] times (a ride), the [title]
 * (from → to, or the stop of a board), [subtitle] (duration and changes, or where the times come from), the line
 * [badges] and header [chips]; then the [rows], and at the bottom "postauto" and [stamp] (when it was made).
 */
data class ShareCard(
    val kicker: String,
    val title: String,
    val departs: ShareTime?,
    val arrives: ShareTime?,
    val subtitle: String?,
    val badges: List<ShareBadge>,
    val chips: List<ShareChip>,
    val rows: List<ShareRow>,
    val stamp: String,
)

/** Rows of a departure board in the image (the screen shows more; the text has the same ones). */
const val SHARE_BOARD_ROWS = 8

/** Rows of a connection list in the image. */
const val SHARE_CONNECTION_ROWS = 5

/** A ride's stops between its first and last one are listed up to this many; more become "n stops". */
const val SHARE_MAX_BETWEEN = 3

private fun badge(line: String?, mode: Mode) = ShareBadge(line?.takeIf { it.isNotBlank() }, mode, lineColorArgb(line, mode))

/** A live time a minute or more off the planned one shows as such (live times can carry seconds). */
private fun shareTime(planned: LocalDateTime, estimated: LocalDateTime?, cancelled: Boolean = false) =
    ShareTime(planned.hm(), estimated?.takeIf { !cancelled && between(planned, it).inWholeMinutes != 0L }?.hm(), cancelled)

private fun strikeChip(s: StrikeStatus, w: ShareWords) = when (s) {
    StrikeStatus.GUARANTEED -> ShareChip(w.strikeGuaranteed, ShareTone.ON_TIME, boxed = true)
    StrikeStatus.MAY_BE_CANCELLED -> ShareChip(w.strikeMayBeCancelled, ShareTone.LATE, boxed = true)
}

private fun platformChip(mode: Mode, platform: String?, planned: String?, w: ShareWords): ShareChip? {
    platform ?: return null
    val train = mode == Mode.TRAIN
    return if (platformChanged(platform, planned)) {
        ShareChip(fillPlaceholders(if (train) w.trackChanged else w.platformChanged, platform, planned.orEmpty()), ShareTone.LATE)
    } else {
        ShareChip(fillPlaceholders(if (train) w.ride.track else w.ride.platform, platform), ShareTone.MUTED)
    }
}

/** "+3" (late), "-1" or "on time" (green); null without a known delay. */
private fun delayChip(minutes: Long?, w: ShareWords): ShareChip? = when {
    minutes == null -> null
    minutes > 0 -> ShareChip("+$minutes", ShareTone.LATE)
    minutes < 0 -> ShareChip("$minutes", ShareTone.ON_TIME)
    else -> ShareChip(w.onTime, ShareTone.ON_TIME)
}

private const val NOTICE_MARK = "⚠"

/** "postauto" goes with this: the time the image was made, with the day when that is not [day]. */
private fun stamp(now: LocalDateTime, day: LocalDate?, w: ShareWords) =
    if (day == null || day == now.date) now.hm() else w.date(now.date) + ", " + now.hm()

// ---- A ride (the details sheet) ----

/**
 * The image of the open ride [d]: its date, departure → arrival (live times when [live] or the ride is tracked), from
 * → to, duration and changes, then each ride with its stops (more than [SHARE_MAX_BETWEEN] in between are folded
 * into "n stops"), changes and walks. [notices]: the board's, for the ⚠ of a ride. Null while nothing has a time.
 */
fun rideCard(d: Details, live: Boolean, notices: List<Notice>, now: LocalDateTime, w: ShareWords): ShareCard? {
    val rides = d.rides()
    val rideLegs = rides.filter { it.leg.mode != Mode.WALK }.ifEmpty { rides }
    val first = rides.firstOrNull() ?: return null
    val day = rides.firstNotNullOfOrNull { it.from.planned }?.date ?: return null
    val lastTo = rides.last().to
    val tracked = live || d.departure?.tracked == true || rides.any { it.leg.tracked }

    val depPlanned = first.from.depPlanned ?: first.from.arrPlanned
    val arrPlanned = lastTo?.let { it.arrPlanned ?: it.depPlanned }
    val anyCancelled = rides.any { it.leg.cancelled }
    val departs = depPlanned?.let { shareTime(it, if (tracked) first.from.depEstimated ?: first.from.arrEstimated else null, anyCancelled) }
    val arrives = arrPlanned?.let { shareTime(it, if (tracked) lastTo?.arrEstimated ?: lastTo?.depEstimated else null, anyCancelled) }

    val subtitle = listOfNotNull(
        if (depPlanned != null && arrPlanned != null) w.duration(between(depPlanned, arrPlanned).parts()) else null,
        if (d.departure == null) w.changes((rideLegs.count { it.leg.mode != Mode.WALK } - 1).coerceAtLeast(0)) else null,
    ).joinToString(" · ").ifEmpty { null }

    val headerChips = buildList {
        val strikes = rideLegs.mapNotNull { it.leg.strike }
        when {
            anyCancelled -> add(ShareChip(w.ride.cancelled, ShareTone.LATE))
            StrikeStatus.MAY_BE_CANCELLED in strikes -> add(strikeChip(StrikeStatus.MAY_BE_CANCELLED, w))
            StrikeStatus.GUARANTEED in strikes -> add(strikeChip(StrikeStatus.GUARANTEED, w))
        }
        if (rideLegs.any { it.leg.marked(notices) }) add(ShareChip(NOTICE_MARK, ShareTone.LATE))
    }

    val rows = mutableListOf<ShareRow>()
    val legs = d.shownLegs()
    legs.forEachIndexed { li, (leg, stops) ->
        if (leg.mode == Mode.WALK) {
            val mins = minutesBetween(leg.from.planned, leg.to.planned)
            rows += ShareRow.Between(w.ride.walk + (mins?.let { " · " + w.minutes(it.toInt()) } ?: "") + " → " + leg.to.name, walk = true)
            return@forEachIndexed
        }
        val prev = legs.getOrNull(li - 1)?.first
        if (prev != null && prev.mode != Mode.WALK) {
            val wait = minutesBetween(prev.to.planned, leg.from.planned)
            rows += ShareRow.Between(w.ride.transfer + (wait?.let { " · " + w.minutes(it.toInt()) } ?: ""), walk = false)
        }
        val chips = buildList {
            leg.strike?.let { add(strikeChip(it, w)) }
            if (leg.cancelled) add(ShareChip(w.ride.cancelled, ShareTone.LATE))
            if (leg.marked(notices)) add(ShareChip(NOTICE_MARK, ShareTone.LATE))
        }
        val ride = rides[li]
        rows += ShareRow.LegHead(badge(leg.line, leg.mode), leg.direction.ifBlank { ride.to?.name.orEmpty() }, chips)
        var shown = stops.ifEmpty { listOfNotNull(ride.from, ride.to) }.filter { it.planned != null }
        if (shown.isEmpty()) return@forEachIndexed
        // A departure row knows its platform; its stop list does not.
        if (li == 0 && shown.first().platform == null && ride.from.platform != null) {
            shown = listOf(shown.first().copy(platform = ride.from.platform, plannedPlatform = ride.from.plannedPlatform)) + shown.drop(1)
        }
        val color = lineColorArgb(leg.line, leg.mode)
        val legLive = tracked || leg.tracked
        fun stopRow(i: Int): ShareRow.Stop {
            val st = shown[i]
            val isFirst = i == 0
            val isLast = i == shown.lastIndex && shown.size > 1
            val planned = if (isLast) st.arrPlanned ?: st.depPlanned else st.depPlanned ?: st.arrPlanned
            val est = if (isLast) st.arrEstimated ?: st.depEstimated else st.depEstimated ?: st.arrEstimated
            return ShareRow.Stop(
                planned?.let { shareTime(it, if (legLive) est else null, leg.cancelled) },
                st.name,
                if (isFirst || isLast) platformChip(leg.mode, st.platform, st.plannedPlatform, w) else null,
                first = isFirst,
                last = isLast,
                argb = color,
            )
        }
        val between = shown.size - 2
        if (between > SHARE_MAX_BETWEEN) {
            rows += stopRow(0)
            rows += ShareRow.Skipped(w.stops(between), color)
            rows += stopRow(shown.lastIndex)
        } else {
            shown.indices.forEach { rows += stopRow(it) }
        }
    }

    return ShareCard(
        kicker = w.date(day),
        title = rides.header(),
        departs = departs,
        arrives = arrives,
        subtitle = subtitle,
        badges = rideLegs.map { badge(it.leg.line, it.leg.mode) },
        chips = headerChips,
        rows = rows,
        stamp = stamp(now, day, w),
    )
}

private fun Leg.marked(notices: List<Notice>) = mode != Mode.WALK && noticeMarks(notices, line, from.depPlanned ?: from.arrPlanned)

// ---- The board on the home screen ----

/** Something is on the board to share: a stop's departures or a connection list with timed rows (after the line filter). */
val UiState.canShareBoard: Boolean
    get() = from != null && !needsDestination && (if (to == null) shownDepartures.isNotEmpty() else timedShownConnections().isNotEmpty())

/**
 * The departures of the image and text: from the first row on screen on, the loaded ones of the chosen lines (also
 * beyond the rows shown so far) that have not left yet (all of them when every one has, e.g. a board for an earlier
 * time), at most [SHARE_BOARD_ROWS].
 */
fun UiState.shareDepartures(now: LocalDateTime): List<Departure> =
    fromFirstShown(filterDepartures(departures, lines), shownDepartures.firstOrNull())
        .let { rows -> rows.filter { !departed(now, it.effective) }.ifEmpty { rows } }
        .take(SHARE_BOARD_ROWS)

/**
 * The connections of the image and text: the shown ones (the list's own choice of rows) that have not left yet, as
 * [shareDepartures], at most [SHARE_CONNECTION_ROWS].
 */
fun UiState.shareConnections(now: LocalDateTime): List<Connection> =
    timedShownConnections()
        .let { rows -> rows.filter { c -> !departed(now, c.departure.estimated ?: c.departure.planned!!) }.ifEmpty { rows } }
        .take(SHARE_CONNECTION_ROWS)

/** The shown connections that have planned departure and arrival times: only those can be drawn or written down. */
private fun UiState.timedShownConnections(): List<Connection> =
    shownConnections.filter { it.departure.planned != null && it.arrival.planned != null }

/** [rows] from [first] on (none without it: nothing is shown). */
private fun <T> fromFirstShown(rows: List<T>, first: T?): List<T> {
    val i = if (first == null) -1 else rows.indexOf(first)
    return if (i < 0) emptyList() else rows.drop(i)
}

/**
 * The image of the board on screen: a stop's next departures, or the next connections from → to. [source]: where the
 * times come from as the screen says it ("Live · 15:27"). Null when there is nothing to share ([canShareBoard]).
 */
fun boardCard(s: UiState, now: LocalDateTime, source: String?, w: ShareWords): ShareCard? {
    val from = s.from ?: return null
    if (!s.canShareBoard) return null
    val live = s.source == Source.LIVE
    val timeChosen = s.time != null
    val rows = mutableListOf<ShareRow>()
    val day: LocalDate
    val badges: List<ShareBadge>
    if (s.to == null) {
        val deps = s.shareDepartures(now)
        day = deps.first().planned.date
        val headers = dayHeaders(deps) { it.planned }
        deps.forEachIndexed { i, d ->
            headers[i]?.let { rows += ShareRow.Day(w.date(it)) }
            val chips = buildList {
                d.strike?.let { add(strikeChip(it, w)) }
                if (s.departureNotice(d)) add(ShareChip(NOTICE_MARK, ShareTone.LATE))
                when {
                    d.cancelled -> add(ShareChip(w.ride.cancelled, ShareTone.LATE))
                    showNoLiveData(d.tracked, d.cancelled, d.effective, now, live, timeChosen) -> add(ShareChip(w.noLiveData, ShareTone.MUTED))
                    live || d.tracked -> delayChip(d.delayMinutes, w)?.let(::add)
                }
                platformChip(d.mode, d.platform, d.plannedPlatform, w)?.let(::add)
            }
            rows += ShareRow.Departure(
                shareTime(d.planned, d.estimated, d.cancelled), badge(d.line, d.mode), d.destination, d.cancelled, chips,
                clock(now, d.effective, d.cancelled, w),
            )
        }
        // A filtered board says which lines it shows.
        badges = if (s.lines.isEmpty()) emptyList() else deps.map { badge(it.line, it.mode) }.distinct()
    } else {
        val cons = s.shareConnections(now)
        day = cons.first().departure.planned!!.date
        val headers = dayHeaders(cons) { it.departure.planned }
        cons.forEachIndexed { i, c ->
            headers[i]?.let { rows += ShareRow.Day(w.date(it)) }
            val dep = c.departure
            val arr = c.arrival
            val depPlanned = dep.planned!!
            val firstRide = c.legs.firstOrNull { it.mode != Mode.WALK }
            val tracked = firstRide?.tracked ?: false
            val departs = dep.estimated ?: depPlanned
            val chips = buildList {
                c.strike?.let { add(strikeChip(it, w)) }
                if (s.connectionNotice(c)) add(ShareChip(NOTICE_MARK, ShareTone.LATE))
                when {
                    c.cancelled -> add(ShareChip(w.ride.cancelled, ShareTone.LATE))
                    showNoLiveData(tracked, c.cancelled, departs, now, live, timeChosen) -> add(ShareChip(w.noLiveData, ShareTone.MUTED))
                    live || tracked -> delayChip(dep.estimated?.let { between(depPlanned, it).inWholeMinutes }, w)?.let(::add)
                }
                firstRide?.let { platformChip(it.mode, it.from.platform, it.from.plannedPlatform, w) }?.let(::add)
            }
            rows += ShareRow.Connection(
                shareTime(depPlanned, dep.estimated, c.cancelled),
                shareTime(arr.planned!!, arr.estimated, c.cancelled),
                listOfNotNull(c.duration?.parts()?.let(w.duration), w.changes(c.transfers)).joinToString(" · "),
                c.legs.filter { it.mode != Mode.WALK || c.legs.size == 1 }.map { badge(it.line, it.mode) },
                chips,
                clock(now, departs, c.cancelled, w),
            )
        }
        badges = emptyList()
    }
    return ShareCard(
        kicker = (if (s.to == null) w.departures else w.connections) + " · " + w.date(day),
        title = if (s.to == null) from.name else from.name + " → " + s.to.name,
        departs = null,
        arrives = null,
        subtitle = source,
        badges = badges,
        chips = emptyList(),
        rows = rows,
        stamp = stamp(now, day, w),
    )
}

/** The end of a board row: "5 min", "now", "departed", or nothing (cancelled, an hour or more away, another day). */
private fun clock(now: LocalDateTime, t: LocalDateTime, cancelled: Boolean, w: ShareWords): ShareChip? = when {
    cancelled -> null
    departed(now, t) -> ShareChip(w.departed, ShareTone.MUTED)
    else -> countdownMinutes(now, t)?.let { ShareChip(if (it == 0L) w.now else w.minutes(it.toInt()), ShareTone.ACCENT) }
}

/**
 * The board as text, with the image or alone: a head line (stop or from → to, what, which day), then a line for each
 * row of the image, live delays in brackets.
 *
 * ```
 * Bozen, Bahnhof · Departures · Sat, Dec 5
 * 07:05 (+3) 201 → Meran · Platform B
 * 07:12 211 → Lana · Cancelled
 * ```
 * ```
 * Bozen, Bahnhof → Meran, Bahnhof · Connections · Sat, Dec 5
 * 07:05 (+2) → 08:05 · 1 h 00 · 1 change · R, 211
 * ```
 */
fun boardShareText(s: UiState, now: LocalDateTime, w: ShareWords): String {
    val from = s.from ?: return ""
    if (!s.canShareBoard) return ""
    val out = mutableListOf<String>()
    if (s.to == null) {
        val deps = s.shareDepartures(now)
        out += listOf(from.name, w.departures, w.date(deps.first().planned.date)).joinToString(" · ")
        val headers = dayHeaders(deps) { it.planned }
        deps.forEachIndexed { i, d ->
            if (i > 0) headers[i]?.let { out += w.date(it) }
            val parts = listOfNotNull(
                timeWithDelay(d.planned, d.estimated) + " " + listOf(d.line, "→", d.destination).filter { it.isNotBlank() }.joinToString(" "),
                d.platform?.let { platformChip(d.mode, it, d.plannedPlatform, w)?.text },
                if (d.cancelled) w.ride.cancelled else null,
                d.strike?.let { strikeChip(it, w).text },
                if (s.departureNotice(d)) NOTICE_MARK else null,
            )
            out += parts.joinToString(" · ")
        }
    } else {
        val cons = s.shareConnections(now)
        out += listOf(from.name + " → " + s.to.name, w.connections, w.date(cons.first().departure.planned!!.date)).joinToString(" · ")
        val headers = dayHeaders(cons) { it.departure.planned }
        cons.forEachIndexed { i, c ->
            if (i > 0) headers[i]?.let { out += w.date(it) }
            val lines = c.legs.filter { it.mode != Mode.WALK }.mapNotNull { it.line?.takeIf(String::isNotBlank) }.joinToString(", ")
            val parts = listOfNotNull(
                timeWithDelay(c.departure.planned, c.departure.estimated) + " → " + timeWithDelay(c.arrival.planned, c.arrival.estimated),
                c.duration?.parts()?.let(w.duration),
                w.changes(c.transfers),
                lines.ifEmpty { null },
                if (c.cancelled) w.ride.cancelled else null,
                c.strike?.let { strikeChip(it, w).text },
                if (s.connectionNotice(c)) NOTICE_MARK else null,
            )
            out += parts.joinToString(" · ")
        }
    }
    return out.joinToString("\n")
}
