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

    /** CsvBytes reads every field as CsvReader does: strings, trimmed ints, GTFS times, exact "1" flags. */
    @Test fun bytesAgreeWithReader() {
        val text = "\uFEFFtrip_id,stop_sequence,arrival_time,pickup_type\r\n" +
            "t1, 7 ,08:05:30,1\r\n" +
            "\r\n" +
            "\"t,2\",12,25:03,0\n" +
            "\"t3\",3, ,\n" +
            "t\u00e4,0012,7:00:00:9,1 \n" +
            "short\n" +
            "t5,4,\t8:00:00\t,\"1\"\n" +
            "last,9,123456:00:00,1"
        val expected = ArrayList<List<Any?>>()
        CsvReader(Buffer().writeUtf8(text)).run {
            val c = listOf(col("trip_id"), col("stop_sequence"), col("arrival_time"), col("pickup_type"), col("missing"))
            forEach { row ->
                expected += listOf(
                    row.at(c[0]), row.at(c[1]).trim().toIntOrNull(), parseGtfsTime(row.at(c[2])), row.at(c[3]) == "1", row.at(c[4]),
                )
            }
        }
        val actual = ArrayList<List<Any?>>()
        CsvBytes(Buffer().writeUtf8(text)).run {
            val c = listOf(col("trip_id"), col("stop_sequence"), col("arrival_time"), col("pickup_type"), col("missing"))
            while (next()) {
                actual += listOf(
                    string(c[0]), runCatching { int(c[1]) }.getOrNull(), gtfsTime(c[2]).takeIf { it != NO_TIME }, isChar(c[3], '1'), string(c[4]),
                )
            }
        }
        assertEquals(expected, actual)
        assertEquals(7, actual.size)
    }

    @Test fun bytesThrowLikeReader() {
        val r = CsvBytes(Buffer().writeUtf8("seq,time\nx1,08::00\n"))
        r.next()
        assertFailsWith<NumberFormatException> { r.int(0) }
        assertFailsWith<NumberFormatException> { r.gtfsTime(1) }
    }

    @Test fun byteKeyMap() {
        val m = ByteKeyMap(2)
        repeat(1000) { m.put("stop:$it", it) }
        m.put("stop:5", 55)
        m.put("H\u00f6he", 7)
        fun get(k: String) = k.encodeToByteArray().let { m.get(it, 0, it.size) }
        assertEquals(999, get("stop:999"))
        assertEquals(55, get("stop:5"))
        assertEquals(7, get("H\u00f6he"))
        assertEquals(-1, get("stop:1000"))
        assertEquals(-1, get(""))
        val padded = "xxstop:42yy".encodeToByteArray()
        assertEquals(42, m.get(padded, 2, 9))
    }
}
