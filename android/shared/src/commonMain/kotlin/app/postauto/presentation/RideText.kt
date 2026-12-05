package app.postauto.presentation

import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.between
import app.postauto.core.hm
import app.postauto.core.monthValue
import app.postauto.core.plusMinutes
import app.postauto.data.Reminder
import app.postauto.data.ReminderKind
import kotlinx.datetime.LocalDateTime

// A ride of the details sheet as plain text (share sheet, calendar notes) and its get-off alarms.

/** Localized words for [shareText]: [platform] / [track] are templates with `%1$s` (or `%1$@`) for the number. */
data class RideWords(
    val platform: String,
    val track: String,
    val transfer: String,
    val walk: String,
    val cancelled: String,
)

/** A calendar entry for a ride: from the first boarding to the last arrival (timetable times). */
data class CalendarEvent(
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val location: String,
    val notes: String,
)

/** The legs the details sheet shows (before its stops have loaded: the departure alone). */
fun Details.shownLegs(): List<Pair<Leg, List<StopTime>>> =
    legs.ifEmpty { listOfNotNull(title?.let { it to emptyList() }) }

/**
 * The head of a connection's details sheet: where it starts ([from], at [departs], live [departsLive]) and ends
 * ([to], [arrives], [arrivesLive]), how long it takes ([duration], timetable times) and how often one changes.
 */
data class RideSummary(
    val from: String,
    val to: String,
    val departs: LocalDateTime?,
    val departsLive: LocalDateTime?,
    val arrives: LocalDateTime?,
    val arrivesLive: LocalDateTime?,
    val duration: DurationParts?,
    val changes: Int,
    /** Only walking (the walk row's details): no "direct" or changes to show. */
    val walkOnly: Boolean = false,
)

/** The summary of a connection's sheet; null for a departure (its header is the line and destination). */
fun rideSummary(d: Details): RideSummary? {
    if (d.departure != null) return null
    val rides = d.rides().ifEmpty { return null }
    val first = rides.first()
    val last = rides.last()
    val arr = last.to
    val departs = first.from.depPlanned ?: first.from.arrPlanned
    val arrives = arr?.let { it.arrPlanned ?: it.depPlanned }
    return RideSummary(
        first.from.name,
        arr?.name ?: last.leg.direction,
        departs,
        first.from.depEstimated ?: first.from.arrEstimated,
        arrives,
        arr?.let { it.arrEstimated ?: it.depEstimated },
        if (departs != null && arrives != null) between(departs, arrives).parts() else null,
        (rides.count { it.leg.mode != Mode.WALK } - 1).coerceAtLeast(0),
        walkOnly = rides.all { it.leg.mode == Mode.WALK },
    )
}

/**
 * The departure reminder of the open details: for a departure (at [stationName]) or a connection's first ride, with
 * the live time as its estimate when there is one, so it rings [lead] minutes before the bus really leaves (and
 * "Reminder set for" says so, see [reminderTime]). Null when it leaves within the lead time or has no stop or time.
 */
fun departureReminder(d: Details, now: LocalDateTime, lead: Int, stationName: String?): Reminder? {
    d.departure?.let { dep ->
        if (dep.effective < now.plusMinutes(lead + 1L)) return null
        return Reminder(dep.stationId, stationName ?: return null, dep.line, dep.mode, dep.destination, dep.planned, lead, dep.estimated)
    }
    val leg = d.legs.map { it.first }.firstOrNull { it.mode != Mode.WALK } ?: return null
    val id = leg.from.stationId ?: return null
    val planned = leg.from.depPlanned ?: return null
    val estimate = leg.from.depEstimated
    if ((estimate ?: planned) < now.plusMinutes(lead + 1L)) return null
    return Reminder(id, leg.from.name, leg.line.orEmpty(), leg.mode, leg.direction.ifBlank { leg.to.name }, planned, lead, estimate)
}

/** When the reminder [r] will ring: [Reminder.leadMinutes] before the departure (its last live time, else planned). */
fun reminderTime(r: Reminder): LocalDateTime = (r.estimate ?: r.planned).plusMinutes(-r.leadMinutes.toLong())

/** Where a ride starts and ends: the leg's own ends, else the ends of its stop list (a departure's final stop). */
internal class Ride(val leg: Leg, val from: StopTime, val to: StopTime?)

internal fun Details.rides(): List<Ride> = shownLegs().mapIndexed { i, (leg, stops) ->
    var from = if (leg.from.planned != null) leg.from else stops.firstOrNull() ?: leg.from
    // A departure row knows its platform; the leg made from it does not.
    val dep = departure
    if (i == 0 && dep != null && from.platform == null) from = from.copy(platform = dep.platform, plannedPlatform = dep.plannedPlatform)
    val to = if (leg.to.planned != null) leg.to else stops.lastOrNull()?.takeIf { it.planned != null && it != stops.first() }
    Ride(leg, from, to)
}

/** "Bozen, Bahnhof → Meran, Bahnhof": where the first ride starts and the last one ends (or heads). */
internal fun List<Ride>.header(): String {
    val last = lastOrNull() ?: return ""
    return first().from.name + " → " + (last.to?.name ?: last.leg.direction)
}

private fun LocalDateTime.dateText() = "${day.pad()}.${date.monthValue.pad()}.$year"

private fun Int.pad() = toString().padStart(2, '0')

/** "07:05", or "07:05 (+3)" when live data has it later (or earlier). */
internal fun timeWithDelay(planned: LocalDateTime?, estimated: LocalDateTime?): String {
    planned ?: return ""
    val delay = estimated?.let { between(planned, it).inWholeMinutes } ?: 0
    return planned.hm() + when {
        delay > 0 -> " (+$delay)"
        delay < 0 -> " ($delay)"
        else -> ""
    }
}

private fun stopLine(st: StopTime, mode: Mode, arriving: Boolean, w: RideWords): String {
    val t = if (arriving) timeWithDelay(st.arrPlanned ?: st.depPlanned, st.arrEstimated ?: st.depEstimated)
    else timeWithDelay(st.depPlanned ?: st.arrPlanned, st.depEstimated ?: st.arrEstimated)
    val platform = st.platform?.let { fillPlaceholders(if (mode == Mode.TRAIN) w.track else w.platform, it) }
    val stop = if (t.isEmpty()) st.name else "$t ${st.name}"
    return listOfNotNull(stop, platform).joinToString(" · ")
}

/**
 * The ride as plain text for the share sheet: a header, the date, then each ride's boarding and alighting stop
 * with times (live delay in brackets), platforms and line, walks and transfers in between.
 *
 * ```
 * Bozen, Bahnhof → Meran, Bahnhof
 * 03.12.2026
 * 07:05 Bozen, Bahnhof · Platform 3
 *    R 201 → Meran
 * 07:40 Lana
 * Change · 5 min
 * ```
 */
fun shareText(d: Details, w: RideWords): String {
    val rides = d.rides()
    if (rides.isEmpty()) return ""
    val out = mutableListOf(rides.header())
    rides.firstNotNullOfOrNull { it.from.planned }?.let { out += it.dateText() }
    rides.forEachIndexed { i, r ->
        val leg = r.leg
        if (leg.mode == Mode.WALK) {
            val mins = walkLegMinutes(leg)
            out += w.walk + (mins?.let { " · $it min" } ?: "") + " → " + leg.to.name
            return@forEachIndexed
        }
        val prev = rides.getOrNull(i - 1)?.leg
        if (prev != null && prev.mode != Mode.WALK) {
            val wait = minutesBetween(prev.to.planned, leg.from.planned)
            out += w.transfer + (wait?.let { " · $it min" } ?: "")
        }
        out += stopLine(r.from, leg.mode, arriving = false, w)
        val line = listOfNotNull(leg.line?.takeIf { it.isNotBlank() }, "→ " + leg.direction.ifBlank { r.to?.name.orEmpty() }).joinToString(" ")
        out += "   " + line + if (leg.cancelled) " · " + w.cancelled else ""
        r.to?.let { out += stopLine(it, leg.mode, arriving = true, w) }
    }
    return out.joinToString("\n")
}

/** A calendar entry for the ride (null while nothing has a time): titled like the shared text, notes = that text. */
fun calendarEvent(d: Details, w: RideWords): CalendarEvent? {
    val rides = d.rides()
    val first = rides.firstOrNull { it.leg.mode != Mode.WALK } ?: rides.firstOrNull() ?: return null
    val start = first.from.depPlanned ?: first.from.planned ?: return null
    val end = rides.lastOrNull()?.to?.let { it.arrPlanned ?: it.planned }?.takeIf { it >= start } ?: start
    return CalendarEvent(rides.header(), start, end, first.from.name, shareText(d, w))
}

/**
 * The get-off alarm for stop [stop] of leg [legIndex] of [d]: about [Reminder.ARRIVAL_LEAD_MINUTES] before the
 * (live, if known) arrival there. Null for a walk, the boarding stop or anything before it, a stop without id, or
 * an arrival too close to [now] to warn about, unless that alarm is already set ([active] keys: it can be removed).
 */
fun arrivalReminder(d: Details, legIndex: Int, stop: StopTime, now: LocalDateTime, active: Set<String> = emptySet()): Reminder? {
    val (leg, _) = d.shownLegs().getOrNull(legIndex) ?: return null
    if (leg.mode == Mode.WALK) return null
    val id = stop.stationId ?: return null
    val dep = d.departure
    val boardId = dep?.stationId ?: leg.from.stationId ?: return null
    val boardPlanned = dep?.planned ?: leg.from.depPlanned ?: return null
    val planned = stop.arrPlanned ?: stop.depPlanned ?: return null
    if (planned <= boardPlanned) return null
    val estimate = stop.arrEstimated ?: stop.depEstimated
    val lead = Reminder.ARRIVAL_LEAD_MINUTES
    val r = Reminder(
        id, stop.name, leg.line ?: dep?.line.orEmpty(), leg.mode, dep?.destination ?: leg.direction.ifBlank { leg.to.name },
        planned, lead, estimate, ReminderKind.ARRIVAL, boardId, boardPlanned,
    )
    return r.takeIf { it.key in active || (estimate ?: planned) >= now.plusMinutes(lead + 1L) }
}
