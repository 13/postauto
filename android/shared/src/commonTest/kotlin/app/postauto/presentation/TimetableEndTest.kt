package app.postauto.presentation

import app.postauto.data.TimetableStore
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimetableEndTest {
    private val today = LocalDate(2026, 12, 5)
    private fun ready(validTo: LocalDate?) = TimetableStore.Status.Ready(LocalDate(2025, 12, 14), validTo, null, 1L)

    @Test fun noteFromAWeekBefore() {
        assertEquals(TimetableEnd(LocalDate(2026, 12, 12), ended = false), timetableEnd(ready(LocalDate(2026, 12, 12)), today))
        assertNull(timetableEnd(ready(LocalDate(2026, 12, 13)), today), "8 days left")
    }

    @Test fun lastDayItselfStillRuns() =
        assertEquals(TimetableEnd(today, ended = false), timetableEnd(ready(today), today))

    @Test fun afterTheLastDay() =
        assertEquals(TimetableEnd(LocalDate(2026, 12, 4), ended = true), timetableEnd(ready(LocalDate(2026, 12, 4)), today))

    @Test fun nothingWithoutADate() {
        assertNull(timetableEnd(ready(null), today))
        assertNull(timetableEnd(TimetableStore.Status.Missing, today))
    }
}
