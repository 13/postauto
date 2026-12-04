package app.postauto.presentation

import app.postauto.core.Notice
import app.postauto.data.Prefs
import com.russhwolf.settings.MapSettings
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class NoticeDismissalsTest {
    private val now = LocalDateTime(2026, 12, 4, 10, 0)
    private val strike = Notice("Streik", "Am Freitag", listOf("201"), alertIds = listOf("2026-2", "2026-1"),
        validity = listOf(LocalDateTime(2026, 12, 4, 0, 0) to LocalDateTime(2026, 12, 5, 0, 0)))
    private val diversion = Notice("Umleitung", "Linie 4", listOf("4"))

    @Test fun keyIsStableAndFollowsTheContent() {
        assertEquals(noticeKey(strike), noticeKey(strike.copy(lines = listOf("1"), alertIds = listOf("2026-1", "2026-2"))))
        assertTrue(noticeKey(strike).startsWith("2026-1,2026-2#"))
        assertTrue(noticeKey(diversion).startsWith("-#"))
        assertNotEquals(noticeKey(strike), noticeKey(strike.copy(text = "Am Freitag und Samstag")), "a changed notice shows again")
    }

    @Test fun dismissedNoticesLeaveTheBannerUntilTheyExpire() {
        val d = dismissNotices(emptyMap(), listOf(strike, diversion), now)
        assertEquals(emptyList(), undismissed(listOf(strike, diversion), d))
        assertEquals(LocalDateTime(2026, 12, 5, 0, 0), d[noticeKey(strike)], "until the end of its validity")
        assertEquals(LocalDateTime(2026, 12, 18, 10, 0), d[noticeKey(diversion)], "no end: two weeks")
        val changed = diversion.copy(title = "Umleitung (neu)")
        assertEquals(listOf(changed), undismissed(listOf(changed), d))
        // The next day the strike's dismissal is pruned, the diversion's kept.
        assertEquals(setOf(noticeKey(diversion)), pruneDismissed(d, LocalDateTime(2026, 12, 5, 8, 0)).keys)
    }

    @Test fun openEndedOrPastValidityKeepsTwoWeeks() {
        val open = strike.copy(validity = listOf(LocalDateTime(2026, 12, 4, 0, 0) to null))
        assertEquals(LocalDateTime(2026, 12, 18, 10, 0), dismissalExpiry(open, now))
        val past = strike.copy(validity = listOf(null to LocalDateTime(2026, 12, 1, 0, 0)))
        assertEquals(LocalDateTime(2026, 12, 18, 10, 0), dismissalExpiry(past, now))
    }

    @Test fun undoBringsThemBack() {
        val d = dismissNotices(emptyMap(), listOf(strike, diversion), now)
        assertEquals(listOf(strike), undismissed(listOf(strike, diversion), undismissNotices(d, listOf(strike))))
    }

    @Test fun keepsAtMostTheMaximum() {
        val many = (1..DISMISS_MAX + 20).map { Notice("n$it", "", emptyList()) }
        assertEquals(DISMISS_MAX, dismissNotices(emptyMap(), many, now).size)
    }

    @Test fun survivesRestartAndIgnoresGarbage() {
        val s = MapSettings()
        val d = dismissNotices(emptyMap(), listOf(strike), now)
        Prefs(s).setDismissedNotices(d)
        assertEquals(d, Prefs(s).dismissedNotices.value)
        Prefs(s).setDismissedNotices(emptyMap())
        assertEquals(emptyMap(), Prefs(s).dismissedNotices.value)
        assertEquals(emptyMap(), Prefs(MapSettings("dismissed_notices" to "{oops")).dismissedNotices.value)
        assertEquals(1, Prefs(MapSettings("dismissed_notices" to """{"a":"2026-12-05T00:00","b":"never"}""")).dismissedNotices.value.size)
    }
}
