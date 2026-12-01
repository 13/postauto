package app.postauto.core

import kotlin.test.assertContentEquals
import kotlin.test.Test
import kotlinx.datetime.LocalDate

class ServiceCalendarTest {
    private val cal = ServiceCalendar(
        mapOf(
            1 to ServiceCalendar.Weekly(0b0011111, 20261201, 20271211), // Mon–Fri
            2 to ServiceCalendar.Weekly(0b1000000, 20261201, 20271211), // Sun
        ),
        mapOf(
            20261225 to listOf(ServiceCalendar.Exception(1, 2), ServiceCalendar.Exception(2, 1)), // Christmas: Sunday service
        ),
    )

    @Test fun weekday() = assertContentEquals(intArrayOf(1), cal.active(LocalDate(2026, 12, 2)))

    @Test fun sunday() = assertContentEquals(intArrayOf(2), cal.active(LocalDate(2026, 12, 6)))

    @Test fun holidayException() = assertContentEquals(intArrayOf(2), cal.active(LocalDate(2026, 12, 25)))

    @Test fun outsideRange() = assertContentEquals(intArrayOf(), cal.active(LocalDate(2028, 1, 3)))
}
