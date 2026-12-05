package app.postauto.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.Test
import okio.Buffer
import okio.IOException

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

    private fun byteLines(text: String): List<String> {
        val lines = ByteLines(Buffer().writeUtf8(text))
        return buildList { while (lines.next()) add(lines.bytes.decodeToString(lines.start, lines.end)) }
    }

    @Test fun byteLinesSplitLikeReadLine() {
        assertEquals(listOf("a,b", "", "c"), byteLines("a,b\n\nc\n"))
        assertEquals(listOf("a", "b"), byteLines("a\r\nb")) // CRLF, and a last line without a newline
        assertEquals(emptyList(), byteLines(""))
        assertEquals(listOf("ä"), byteLines("ä\n"))
    }

    @Test fun byteLinesAcrossBufferRefills() {
        val rows = List(50_000) { "\"s$it\",\"46.${it}\",\"11.5\",\"$it\"" }
        assertEquals(rows, byteLines(rows.joinToString("\n")))
        val long = "x".repeat(MAX_LINE.toInt())
        assertEquals(listOf("a", long, "b"), byteLines("a\n$long\nb\n"))
    }

    @Test fun byteLinesRejectOverlongLine() {
        assertFailsWith<IOException> { byteLines("a\n" + "x".repeat(MAX_LINE.toInt() + 1) + "\nb") }
        assertFailsWith<IOException> { byteLines("x".repeat(3 * MAX_LINE.toInt())) }
    }
}
