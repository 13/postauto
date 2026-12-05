package app.postauto.presentation

import app.postauto.core.Mode
import app.postauto.core.plusMinutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

class DisplayTest {
    @Test fun countdownWithinAnHour() {
        val now = LocalDateTime(2026, 12, 1, 10, 0, 30)
        assertEquals(0, countdownMinutes(now, LocalDateTime(2026, 12, 1, 9, 59)))
        assertEquals(0, countdownMinutes(now, LocalDateTime(2026, 12, 1, 10, 0)))
        assertEquals(59, countdownMinutes(now, LocalDateTime(2026, 12, 1, 10, 59)))
        assertNull(countdownMinutes(now, LocalDateTime(2026, 12, 1, 11, 0)))
    }

    /** The reported board at 07:07: yesterday's 20:17 and today's 06:34 had said "now". */
    @Test fun pastRowsAreDepartedNotNow() {
        val now = LocalDateTime(2026, 12, 5, 7, 7, 40)
        assertNull(countdownMinutes(now, LocalDateTime(2026, 12, 4, 20, 17)))
        assertTrue(departed(now, LocalDateTime(2026, 12, 4, 20, 17)))
        assertNull(countdownMinutes(now, LocalDateTime(2026, 12, 5, 6, 34)))
        assertTrue(departed(now, LocalDateTime(2026, 12, 5, 6, 34)))
        // "now" only from a minute past to due.
        assertEquals(0, countdownMinutes(now, LocalDateTime(2026, 12, 5, 7, 6)))
        assertFalse(departed(now, LocalDateTime(2026, 12, 5, 7, 6)))
        assertNull(countdownMinutes(now, LocalDateTime(2026, 12, 5, 7, 5)))
        assertTrue(departed(now, LocalDateTime(2026, 12, 5, 7, 5)))
        assertEquals(8, countdownMinutes(now, LocalDateTime(2026, 12, 5, 7, 15)))
        assertFalse(departed(now, LocalDateTime(2026, 12, 5, 7, 15)))
    }

    @Test fun otherDaysGetNoCountdown() {
        val now = LocalDateTime(2026, 12, 5, 23, 50)
        assertNull(countdownMinutes(now, LocalDateTime(2026, 12, 6, 0, 10))) // tomorrow: the day header says so
        assertFalse(departed(now, LocalDateTime(2026, 12, 6, 0, 10)))
    }

    @Test fun noLiveDataWindow() {
        val now = LocalDateTime(2026, 12, 1, 10, 0)
        fun f(min: Long = 14, tracked: Boolean = false, cancelled: Boolean = false, live: Boolean = true, chosen: Boolean = false) =
            showNoLiveData(tracked, cancelled, now.plusMinutes(min), now, live, chosen)
        assertTrue(f(14))
        assertFalse(f(16))
        assertFalse(f(chosen = true))
        assertFalse(f(tracked = true))
        assertFalse(f(cancelled = true))
        assertFalse(f(live = false))
        assertFalse(f(-5)) // departed: "no live data" means nothing any more
        assertTrue(f(-1))
    }

    @Test fun durationParts() = assertEquals(DurationParts(1, 5), 65.minutes.parts())

    @Test fun dayKinds() {
        val d = LocalDate(2026, 12, 31)
        assertEquals(DayKind.TODAY, dayKind(d, d))
        assertEquals(DayKind.TOMORROW, dayKind(LocalDate(2027, 1, 1), d))
        assertEquals(DayKind.YESTERDAY, dayKind(LocalDate(2026, 12, 30), d))
        assertEquals(DayKind.OTHER, dayKind(LocalDate(2026, 12, 29), d))
    }

    @Test fun lineColoursAreStable() {
        assertEquals(0xFFB71C1C, lineColorArgb("R", Mode.TRAIN))
        assertEquals(0xFF616161, lineColorArgb(null, Mode.WALK))
        // "221".hashCode() = 49649 → 49649 % 8 = 1 → 0xFF00796B; same algorithm on JVM, Android and Kotlin/Native.
        assertEquals(0xFF00796B, lineColorArgb("221", Mode.BUS))
    }

    @Test fun placeholders() =
        assertEquals("Bus 221 um 10:05 · 50%", fillPlaceholders("Bus %1\$@ um %2\$s · 50%%", "221", "10:05"))

    /** Its hash is Int.MIN_VALUE, whose absolute value is still negative: safe only while the palette size divides 2^31. */
    @Test fun lineWhoseHashHasNoPositiveValueStillGetsAColour() {
        assertEquals(Int.MIN_VALUE, "polygenelubricants".hashCode())
        assertTrue(lineColorArgb("polygenelubricants", Mode.BUS) >= 0xFF000000)
    }

    @Test fun dayHeadersWhenRowsSpanDays() {
        fun t(day: Int, h: Int, m: Int) = LocalDateTime(2026, 12, day, h, m)
        val oneDay = listOf(t(5, 7, 15), t(5, 7, 45))
        assertEquals(emptyMap(), dayHeaders(oneDay) { it })
        val rows = listOf(t(4, 20, 17), null, t(4, 20, 47), t(5, 6, 34), t(5, 7, 15), t(6, 6, 34))
        assertEquals(mapOf(0 to LocalDate(2026, 12, 4), 3 to LocalDate(2026, 12, 5), 5 to LocalDate(2026, 12, 6)), dayHeaders(rows) { it })
    }
}
