package app.postauto.presentation

import app.postauto.data.TimetableStore
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * The offline timetable's [lastDay], when it is near or past, for a note on the start screen: without internet there
 * is nothing to show after it, and the provider has not always published the next timetable in time (in 2026 it
 * dropped the next year from the feed a week before the December change). [ended]: the last day has passed.
 */
data class TimetableEnd(val lastDay: LocalDate, val ended: Boolean)

/** Days before the last day from which the start screen says so. */
const val TIMETABLE_END_NOTE_DAYS = 7

/** The note for [status] on [today], or null when the timetable runs longer (or there is none: that has its own card). */
fun timetableEnd(status: TimetableStore.Status, today: LocalDate): TimetableEnd? {
    val last = (status as? TimetableStore.Status.Ready)?.validTo ?: return null
    return when {
        last < today -> TimetableEnd(last, ended = true)
        today.daysUntil(last) <= TIMETABLE_END_NOTE_DAYS -> TimetableEnd(last, ended = false)
        else -> null
    }
}
