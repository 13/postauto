package app.postauto.presentation

import app.postauto.core.Station
import app.postauto.data.Favorite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShortcutsTest {
    private val tirol = Station("it:1:10", "Dorf Tirol, Busbahnhof")
    private val meran = Station("it:1:20", "Meran")
    private fun stop(n: Int) = Station("it:1:$n", "Stop $n")

    @Test fun firstFourInOrder() {
        val favs = (1..6).map { Favorite(stop(it), null) }
        assertEquals(listOf("it:1:1", "it:1:2", "it:1:3", "it:1:4"), favoriteShortcuts(favs).map { it.fromId })
    }

    @Test fun routeLabelsAndIds() {
        val s = favoriteShortcuts(listOf(Favorite(tirol, meran))).single()
        assertEquals("it:1:10|it:1:20", s.id)
        assertEquals("it:1:10", s.fromId)
        assertEquals("it:1:20", s.toId)
        assertEquals("Dorf Tirol, Busbahnhof → Meran", s.longLabel)
        assertEquals("Meran", s.shortLabel, "a route is named by where it goes")
    }

    @Test fun stopShortLabelIsEllipsized() {
        val s = favoriteShortcuts(listOf(Favorite(tirol, null))).single()
        assertEquals(null, s.toId)
        assertEquals("Dorf Tirol, Busbahnhof", s.longLabel)
        assertEquals("Dorf Tiro…", s.shortLabel)
        assertTrue(s.shortLabel.length <= SHORT_LABEL_MAX)
    }

    @Test fun ellipsizeTrimsSeparators() {
        assertEquals("Meran…", ellipsize("Meran, Bahnhof", 7))
        assertEquals("Meran", ellipsize("Meran", 5))
    }

    @Test fun debugReportHasHeaderThenLines() {
        val r = debugReport("0.4.0 (4) abc", "Pixel 8, Android 16", listOf("l1", "l2"))
        assertEquals("postauto debug log\nApp: 0.4.0 (4) abc\nDevice: Pixel 8, Android 16\n\nl1\nl2\n", r)
        assertTrue(debugReport("a", "d", emptyList()).endsWith("(no log lines)\n"))
    }
}
