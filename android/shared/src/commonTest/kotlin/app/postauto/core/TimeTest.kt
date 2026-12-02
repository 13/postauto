package app.postauto.core

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeTest {
    private fun rome(y: Int, mo: Int, d: Int, h: Int) = LocalDateTime(y, mo, d, h, 0).toInstant(ZONE)

    @Test fun secondsUntilAcrossSpringForward() {
        assertEquals(8 * 3600L, secondsUntil(rome(2026, 3, 28, 22), LocalDateTime(2026, 3, 29, 7, 0)))
    }

    @Test fun secondsUntilAcrossFallBack() {
        assertEquals(10 * 3600L, secondsUntil(rome(2026, 10, 24, 22), LocalDateTime(2026, 10, 25, 7, 0)))
    }
}
