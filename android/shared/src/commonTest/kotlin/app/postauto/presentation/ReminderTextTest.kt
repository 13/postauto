package app.postauto.presentation

import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class ReminderTextTest {
    @Test fun bodyFillsTimeAndStation() =
        assertEquals("Abfahrt 07:05 ab Tirolo", reminderBody("Abfahrt %1\$@ ab %2\$@", LocalDateTime(2026, 12, 1, 7, 5), "Tirolo"))
}
