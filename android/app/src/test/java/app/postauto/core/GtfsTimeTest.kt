package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** GTFS times count from "noon minus 12 h" of the service day, which is not midnight on DST-change days. */
class GtfsTimeTest {
    private fun h(hours: Double) = (hours * 3600).toInt()

    @Test fun normalDayStartsAtMidnight() {
        val d = LocalDate.of(2026, 12, 1)
        assertEquals(LocalDateTime.of(2026, 12, 1, 11, 17), gtfsTime(d, h(11.0 + 17 / 60.0)))
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 10), gtfsTime(d, h(24.0 + 10 / 60.0)))
    }

    @Test fun springForwardDay() {
        // 28 Mar 2027: clocks jump 02:00 → 03:00. The service day starts at 23:00 the evening before.
        val d = LocalDate.of(2027, 3, 28)
        assertEquals(LocalDateTime.of(2027, 3, 28, 0, 30), gtfsTime(d, h(1.5)))
        assertEquals(LocalDateTime.of(2027, 3, 28, 8, 0), gtfsTime(d, h(8.0)))
    }

    @Test fun fallBackDay() {
        // 31 Oct 2027: clocks go 03:00 → 02:00. The service day starts at 01:00.
        val d = LocalDate.of(2027, 10, 31)
        assertEquals(LocalDateTime.of(2027, 10, 31, 1, 30), gtfsTime(d, h(0.5)))
        assertEquals(LocalDateTime.of(2027, 10, 31, 8, 0), gtfsTime(d, h(8.0)))
    }

    @Test fun roundTrip() {
        for (d in listOf(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 3, 28), LocalDate.of(2027, 10, 31))) {
            for (s in listOf(0, h(5.25), h(11.0), h(23.5), h(25.0))) assertEquals(s, gtfsSeconds(d, gtfsTime(d, s)), "$d $s")
        }
    }
}
