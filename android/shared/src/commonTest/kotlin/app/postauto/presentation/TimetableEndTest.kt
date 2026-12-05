package app.postauto.presentation

import app.postauto.data.TimetableStore
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimetableEndTest {
    private val today = LocalDate(2026, 12, 5)
    private fun ready(validTo: LocalDate?) = TimetableStore.Status.Ready(LocalDate(2025, 12, 14), validTo, null, 1L)

    @Test fun noNoteBeforeTheEnd() {
        assertNull(timetableEnd(ready(LocalDate(2026, 12, 12)), today), "a week left")
        assertNull(timetableEnd(ready(today), today), "the last day itself still runs")
    }

    @Test fun endedNoteAfterTheLastDay() =
        assertEquals(LocalDate(2026, 12, 4), timetableEnd(ready(LocalDate(2026, 12, 4)), today)?.lastDay)

    @Test fun nothingWithoutADate() {
        assertNull(timetableEnd(ready(null), today))
        assertNull(timetableEnd(TimetableStore.Status.Missing, today))
    }
}
