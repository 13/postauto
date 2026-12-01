package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class EfaParserTest {
    private fun res(name: String) = javaClass.getResource("/efa/$name")!!.readText()

    @Test fun departures() {
        val d = EfaParser.departures(res("dm_dorf_tirol.json"), "it:22021:2401")
        assertEquals(3, d.size)
        val first = d[0]
        assertEquals(LocalDateTime.of(2026, 12, 1, 15, 47), first.planned) // 14:47Z = 15:47 CET
        assertEquals(0L, first.delayMinutes)
        assertEquals("221", first.line)
        assertEquals(Mode.BUS, first.mode)
        assertEquals("Meran Bahnhof", first.destination)
        assertFalse(first.cancelled)
        assertNull(d[1].estimated)
    }

    @Test fun connectionsWithTransfer() {
        val c = EfaParser.connections(res("trip_dorf_tirol_brixen.json"))
        assertTrue(c.isNotEmpty())
        val j = c[0]
        assertEquals(1, j.transfers)
        assertEquals("221", j.legs[0].line)
        assertEquals(Mode.BUS, j.legs[0].mode)
        assertEquals(Mode.TRAIN, j.legs[1].mode)
        assertEquals("REG", j.legs[1].line)
        assertEquals("it:22021:2401", j.legs[0].from.stationId)
        assertEquals("it:22021:998", j.legs.last().to.stationId)
        assertEquals(LocalDateTime.of(2026, 12, 1, 15, 17), j.departure.planned)
        assertEquals("A", j.legs[0].from.platform)
        assertTrue(j.legs[0].stops.size >= 2)
    }

    @Test fun timeConversionHandlesSummerTime() =
        assertEquals(LocalDateTime.of(2027, 7, 1, 10, 0), EfaParser.time("2027-07-01T08:00:00Z"))

    @Test fun noticesAreMergedPerText() {
        val body = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText()
        val n = EfaParser.notices(body)
        // 28 info entries on two departures, but only two different texts
        assertEquals(2, n.size, n.map { it.title }.toString())
        assertTrue(n.any { it.title.startsWith("Bozen: Strecken wegen Fußballspiel") })
        assertTrue(n.all { it.lines == listOf("7B") })
        assertTrue(n.all { it.text.isNotBlank() })
        assertEquals(4, EfaParser.departures(body, "it:22021:468").size)
    }

    @Test fun noNoticesInPlainBoard() {
        val body = javaClass.getResource("/efa/dm_dorf_tirol.json")!!.readText()
        assertTrue(EfaParser.notices(body).isEmpty())
    }
}
