package app.postauto.presentation

import app.postauto.data.TimetableStore
import kotlinx.datetime.LocalDate

/**
 * The offline timetable's [lastDay] once it has passed, for a note on the start screen: without internet there is
 * nothing to show after it. There is deliberately no warning before the end: the daily background check
 * ([TimetableStore.isStale]) brings a newly published timetable in time, and a warning could not be acted on.
 */
data class TimetableEnd(val lastDay: LocalDate)

/** The note for [status] on [today], or null while the timetable still runs (or there is none: that has its own card). */
fun timetableEnd(status: TimetableStore.Status, today: LocalDate): TimetableEnd? {
    val last = (status as? TimetableStore.Status.Ready)?.validTo ?: return null
    return if (last < today) TimetableEnd(last) else null
}
