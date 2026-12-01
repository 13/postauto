package app.postauto.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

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

    @Test fun weekday() = assertArrayEquals(intArrayOf(1), cal.active(LocalDate.of(2026, 12, 2)))

    @Test fun sunday() = assertArrayEquals(intArrayOf(2), cal.active(LocalDate.of(2026, 12, 6)))

    @Test fun holidayException() = assertArrayEquals(intArrayOf(2), cal.active(LocalDate.of(2026, 12, 25)))

    @Test fun outsideRange() = assertArrayEquals(intArrayOf(), cal.active(LocalDate.of(2028, 1, 3)))
}
