package app.postauto.presentation

import app.postauto.core.Departure
import app.postauto.core.ZONE
import app.postauto.core.between
import app.postauto.core.plusMinutes
import app.postauto.data.LiveTime
import app.postauto.data.Reminder
import app.postauto.data.ReminderKind
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * What an iOS Live Activity shows for a ride with a departure reminder. Times are seconds since 1970; [color] is the
 * line's 0xRRGGBB. [delayMinutes] is 0 when on time or unknown.
 */
data class RideActivity(
    val key: String,
    val line: String,
    val color: Long,
    val destination: String,
    val stop: String,
    val planned: Double,
    val expected: Double,
    val delayMinutes: Int,
    val cancelled: Boolean,
    /** The stop the ride leaves from: tapping the Live Activity opens its board. */
    val stationId: String,
)

/**
 * The rides that should have a Live Activity at [now]: departure reminders (not get-off alarms) whose bus has not left
 * more than a minute ago, by the last known live time. [cancelled]: reminder keys whose trip the live data cancelled.
 */
fun rideActivities(reminders: List<Reminder>, cancelled: Set<String>, now: LocalDateTime, zone: TimeZone = ZONE): List<RideActivity> =
    reminders
        .filter { it.kind == ReminderKind.DEPARTURE && now < (it.estimate ?: it.planned).plusMinutes(1) }
        .sortedBy { it.estimate ?: it.planned }
        .map { r ->
            val expected = r.estimate ?: r.planned
            RideActivity(
                key = r.key,
                line = r.line,
                color = lineColorArgb(r.line, r.mode) and 0xFFFFFFL,
                destination = r.destination,
                stop = r.stationName,
                planned = r.planned.toInstant(zone).epochSeconds.toDouble(),
                expected = expected.toInstant(zone).epochSeconds.toDouble(),
                delayMinutes = between(r.planned, expected).inWholeMinutes.toInt(),
                cancelled = r.key in cancelled,
                stationId = r.stationId,
            )
        }

/**
 * Live times a departure board gives for departure reminders: the reminder's trip is the row with its line and
 * planned time at its stop (as [app.postauto.data.Reminders.check] matches it). Rows with no real-time information
 * (plain timetable) say nothing and are left out. [boardStationId]: the stop the board is for.
 */
fun reminderLiveTimes(reminders: List<Reminder>, boardStationId: String, departures: List<Departure>): Map<String, LiveTime> =
    reminders
        .filter { it.kind == ReminderKind.DEPARTURE }
        .mapNotNull { r ->
            val d = departures.firstOrNull {
                (r.stationId == boardStationId || r.stationId == it.stationId) && it.line == r.line && it.planned == r.planned
            } ?: return@mapNotNull null
            if (d.estimated == null && !d.tracked && !d.cancelled) return@mapNotNull null
            r.key to LiveTime(d.effective, d.cancelled)
        }
        .toMap()
