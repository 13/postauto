package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CsvTest {
    @Test fun quotedFields() = assertEquals(listOf("a", "b,c", "d\"e", ""), parseCsvLine("\"a\",\"b,c\",\"d\"\"e\",\"\""))

    @Test fun plainAndTrailingEmpty() = assertEquals(listOf("1", "", "x", ""), parseCsvLine("1,,x,"))

    @Test fun single() = assertEquals(listOf("only"), parseCsvLine("only"))

    @Test fun gtfsTimes() {
        assertEquals(11 * 3600 + 17 * 60, parseGtfsTime("11:17:00"))
        assertEquals(25 * 3600 + 3 * 60, parseGtfsTime("25:03:00"))
        assertNull(parseGtfsTime(""))
    }

    @Test fun stations() {
        assertEquals("it:22021:2014", stationOf("it:22021:2014:0:535"))
        assertEquals("it:22021:210", stationOf("Parentit:22021:210"))
        assertEquals("weird", stationOf("weird"))
    }
}
