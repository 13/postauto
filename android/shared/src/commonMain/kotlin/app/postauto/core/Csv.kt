package app.postauto.core

import okio.BufferedSource
import okio.IOException

const val MAX_LINE = 64L * 1024

/** Next line without its terminator, or null at the end. A line longer than [MAX_LINE] is an error, not an allocation. */
fun BufferedSource.readLineCapped(): String? {
    if (indexOf('\n'.code.toByte(), 0, MAX_LINE + 1) >= 0) return readUtf8LineStrict(MAX_LINE)
    if (exhausted()) return null
    if (request(MAX_LINE + 1)) throw IOException("line longer than $MAX_LINE bytes")
    return readUtf8() // final line without a newline
}

/**
 * The lines of [source] as byte ranges ([start] until [end] of [bytes], a reused buffer) without their terminator (`\n`
 * or `\r\n`): no String per line, for files with millions of rows. A line longer than [MAX_LINE] is an error, as in
 * [readLineCapped].
 */
class ByteLines(private val source: BufferedSource) {
    /** Room for a whole line after the unread rest is moved to the front: the rest is at most [MAX_LINE] bytes. */
    val bytes = ByteArray(2 * MAX_LINE.toInt() + 2)
    var start = 0
        private set
    var end = 0
        private set
    private var pos = 0 // first byte not yet returned
    private var limit = 0 // end of the bytes read so far
    private var eof = false

    /** Moves to the next line; false at the end. */
    fun next(): Boolean {
        var scan = pos
        while (true) {
            val b = bytes
            var i = scan
            while (i < limit && b[i] != NL) i++
            if (i < limit) {
                if (i - pos > MAX_LINE) throw IOException("line longer than $MAX_LINE bytes")
                line(pos, i)
                pos = i + 1
                return true
            }
            if (eof) {
                if (pos >= limit) return false
                if (limit - pos > MAX_LINE) throw IOException("line longer than $MAX_LINE bytes")
                line(pos, limit) // the last line, without a newline
                pos = limit
                return true
            }
            if (limit - pos > MAX_LINE) throw IOException("line longer than $MAX_LINE bytes")
            if (pos > 0) {
                b.copyInto(b, 0, pos, limit)
                limit -= pos
                pos = 0
            }
            scan = limit
            val r = source.read(b, limit, b.size - limit)
            if (r < 0) eof = true else limit += r
        }
    }

    private fun line(from: Int, to: Int) {
        start = from
        end = if (to > from && bytes[to - 1] == CR) to - 1 else to
    }

    private companion object {
        const val NL = '\n'.code.toByte()
        const val CR = '\r'.code.toByte()
    }
}

/** Parses one CSV line (RFC 4180 quoting, no embedded newlines — fine for GTFS). */
fun parseCsvLine(line: String, out: ArrayList<String> = ArrayList()): ArrayList<String> {
    out.clear()
    val n = line.length
    val sb = StringBuilder()
    var i = 0
    while (true) {
        sb.setLength(0)
        if (i < n && line[i] == '"') {
            i++
            while (i < n) {
                val c = line[i]
                if (c == '"') {
                    if (i + 1 < n && line[i + 1] == '"') {
                        sb.append('"')
                        i += 2
                    } else {
                        i++
                        break
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            while (i < n && line[i] != ',') i++
        } else {
            while (i < n && line[i] != ',') sb.append(line[i++])
        }
        out.add(sb.toString())
        if (i >= n) break
        i++ // skip the comma; a trailing comma yields a final empty field
    }
    return out
}

/** Streams a GTFS CSV file: calls [onRow] with a column accessor for each data row. */
class CsvReader(private val reader: BufferedSource) {
    private val header: Map<String, Int>

    init {
        val h = reader.readLineCapped()?.removePrefix("\uFEFF") ?: ""
        header = parseCsvLine(h).mapIndexed { i, s -> s.trim() to i }.toMap()
    }

    fun has(column: String) = column in header

    fun col(column: String): Int = header[column] ?: -1

    fun forEach(onRow: (List<String>) -> Unit) {
        val buf = ArrayList<String>(16)
        while (true) {
            val line = reader.readLineCapped() ?: break
            if (line.isEmpty()) continue
            onRow(parseCsvLine(line, buf))
        }
    }
}

fun List<String>.at(i: Int): String = if (i in indices) this[i] else ""

/** "25:03:00" -> seconds since service-day midnight; blank -> null. */
fun parseGtfsTime(s: String): Int? {
    if (s.isBlank()) return null
    val p = s.trim().split(':')
    if (p.size < 2) return null
    return p[0].toInt() * 3600 + p[1].toInt() * 60 + (p.getOrNull(2)?.toInt() ?: 0)
}

/** GTFS stop id -> station id: 'it:22021:2014:0:535' -> 'it:22021:2014'; 'Parentit:22021:210' -> 'it:22021:210'. */
fun stationOf(stopId: String): String {
    if (stopId.startsWith("Parent")) return stopId.removePrefix("Parent")
    val parts = stopId.split(':')
    return if (parts.size >= 3) parts.take(3).joinToString(":") else stopId
}

/**
 * Splits the line [from] until [to] of [b] into [cols] fields ([start]/[end] exclusive, quotes stripped; missing fields
 * empty, extra ones ignored). False when a quoted field contains a quote or comma of its own: the caller then uses
 * [parseCsvLine], which these fields always agree with otherwise.
 */
internal fun splitCsvFields(b: ByteArray, from: Int, to: Int, start: IntArray, end: IntArray, cols: Int): Boolean {
    var i = from
    var f = 0
    while (f < cols) {
        if (i < to && b[i] == QUOTE) {
            var close = i + 1
            while (close < to && b[close] != QUOTE) close++
            if (close >= to) return false
            start[f] = i + 1
            end[f] = close
            i = close + 1
            if (i < to && b[i] != COMMA) return false
        } else {
            var j = i
            while (j < to && b[j] != COMMA) j++
            start[f] = i
            end[f] = j
            i = j
        }
        f++
        if (i >= to) break
        i++ // the comma
    }
    for (k in f until cols) {
        start[k] = from
        end[k] = from
    }
    return true
}

private const val QUOTE = '"'.code.toByte()
private const val COMMA = ','.code.toByte()
private const val SPACE = ' '.code.toByte()
private const val COLON = ':'.code.toByte()
private const val ZERO = '0'.code.toByte()

/** [parseGtfsTime]'s "no time" in [CsvBytes.gtfsTime], which returns a plain Int (no boxing per field). */
internal const val NO_TIME = Int.MIN_VALUE

/**
 * A GTFS CSV file read row by row as byte ranges, like [CsvReader] but with no String per line or field: for
 * stop_times.txt (1.2 million rows), where the Strings took most of the import's time on a phone. Each field reads
 * exactly as [CsvReader] would give it ([string], [int], [gtfsTime] agree with `at`, `trim().toInt()` and
 * [parseGtfsTime], errors included).
 */
internal class CsvBytes(source: BufferedSource) {
    private val header: Map<String, Int>
    private val cols: Int
    private val lines: ByteLines
    private val start: IntArray
    private val end: IntArray
    private val fallback = ArrayList<String>()

    /** The current row's bytes (the line buffer, or a copy for a row with quotes inside a field). */
    private var bytes = ByteArray(0)

    init {
        val names = parseCsvLine(source.readLineCapped()?.removePrefix("﻿") ?: "")
        header = names.mapIndexed { i, s -> s.trim() to i }.toMap()
        cols = names.size
        start = IntArray(cols)
        end = IntArray(cols)
        lines = ByteLines(source)
    }

    fun has(column: String) = column in header

    /** The column's index, or -1 when the file has no such column (its fields then read as empty). */
    fun col(column: String): Int = header[column] ?: -1

    /** Moves to the next row (empty lines are skipped); false at the end. */
    fun next(): Boolean {
        while (lines.next()) {
            if (lines.start == lines.end) continue
            bytes = lines.bytes
            if (splitCsvFields(bytes, lines.start, lines.end, start, end, cols)) return true
            // Quotes inside a field: the general parser, its fields laid out one after another.
            val f = parseCsvLine(bytes.decodeToString(lines.start, lines.end), fallback)
            val parts = Array(cols) { f.at(it).encodeToByteArray() }
            val joined = ByteArray(parts.sumOf { it.size })
            var at = 0
            parts.forEachIndexed { i, p ->
                p.copyInto(joined, at)
                start[i] = at
                at += p.size
                end[i] = at
            }
            bytes = joined
            return true
        }
        return false
    }

    private fun from(c: Int) = if (c in 0 until cols) start[c] else 0
    private fun to(c: Int) = if (c in 0 until cols) end[c] else 0

    fun string(c: Int): String = bytes.decodeToString(from(c), to(c))

    /** The field is exactly the one character [ch] (as `at(c) == "1"`). */
    fun isChar(c: Int, ch: Char): Boolean {
        val f = from(c)
        return to(c) - f == 1 && bytes[f] == ch.code.toByte()
    }

    /** The field's value in [map], or -1 when it has none. */
    fun lookup(c: Int, map: ByteKeyMap): Int = map.get(bytes, from(c), to(c))

    /** The field's bytes equal [other][0 until [len]]. */
    fun sameAs(c: Int, other: ByteArray, len: Int): Boolean {
        val f = from(c)
        if (to(c) - f != len) return false
        for (i in 0 until len) if (bytes[f + i] != other[i]) return false
        return true
    }

    /** Copies the field into [into] (grown when too small) and returns it; its length is [length]. */
    fun copy(c: Int, into: ByteArray): ByteArray {
        val f = from(c)
        val n = to(c) - f
        val out = if (into.size >= n) into else ByteArray(n * 2)
        bytes.copyInto(out, 0, f, f + n)
        return out
    }

    fun length(c: Int) = to(c) - from(c)

    /** `string(c).trim().toInt()`, throwing [NumberFormatException] the same way. */
    fun int(c: Int): Int {
        var i = from(c)
        var e = to(c)
        while (i < e && bytes[i] == SPACE) i++
        while (e > i && bytes[e - 1] == SPACE) e--
        if (e - i in 1..9) {
            var v = 0
            var k = i
            while (k < e) {
                val d = bytes[k] - ZERO
                if (d !in 0..9) break
                v = v * 10 + d
                k++
            }
            if (k == e) return v
        }
        return string(c).trim().toInt()
    }

    /** [parseGtfsTime] of the field, [NO_TIME] for its null; throws as it does. */
    fun gtfsTime(c: Int): Int {
        var i = from(c)
        var e = to(c)
        while (i < e && bytes[i] == SPACE) i++
        while (e > i && bytes[e - 1] == SPACE) e--
        if (i == e) return NO_TIME
        // "H:MM" or "H:MM:SS" with plain digits (at most 6 per part); anything else goes the general way.
        var total = 0
        var parts = 0
        var k = i
        while (true) {
            val p0 = k
            var v = 0
            while (k < e && bytes[k] != COLON) {
                val d = bytes[k] - ZERO
                if (d !in 0..9 || k - p0 >= 6) return parseGtfsTime(string(c)) ?: NO_TIME
                v = v * 10 + d
                k++
            }
            if (k == p0) return parseGtfsTime(string(c)) ?: NO_TIME
            total += v * when (parts) { 0 -> 3600; 1 -> 60; else -> 1 }
            parts++
            if (k == e) break
            if (parts == 3) return parseGtfsTime(string(c)) ?: NO_TIME
            k++ // the colon
            if (k == e) return parseGtfsTime(string(c)) ?: NO_TIME
        }
        return if (parts < 2) parseGtfsTime(string(c)) ?: NO_TIME else total
    }
}

/**
 * String keys (as UTF-8) to non-negative ints, looked up by a range of bytes: no String per lookup. Open addressing;
 * a later [put] of the same key replaces the value, as in a map.
 */
internal class ByteKeyMap(expected: Int) {
    private var keys = arrayOfNulls<ByteArray>(capacityFor(expected))
    private var values = IntArray(keys.size)
    private var size = 0

    fun put(key: String, value: Int) {
        require(value >= 0)
        if ((size + 1) * 2 > keys.size) grow()
        val k = key.encodeToByteArray()
        var slot = hash(k, 0, k.size) and (keys.size - 1)
        while (true) {
            val existing = keys[slot]
            if (existing == null) {
                keys[slot] = k
                values[slot] = value
                size++
                return
            }
            if (existing.contentEquals(k)) {
                values[slot] = value
                return
            }
            slot = (slot + 1) and (keys.size - 1)
        }
    }

    /** The value of the key spelled by [b][from until to], or -1 without one. */
    fun get(b: ByteArray, from: Int, to: Int): Int {
        var slot = hash(b, from, to) and (keys.size - 1)
        val n = to - from
        while (true) {
            val k = keys[slot] ?: return -1
            if (k.size == n) {
                var i = 0
                while (i < n && k[i] == b[from + i]) i++
                if (i == n) return values[slot]
            }
            slot = (slot + 1) and (keys.size - 1)
        }
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        keys = arrayOfNulls(oldKeys.size * 2)
        values = IntArray(keys.size)
        for (i in oldKeys.indices) {
            val k = oldKeys[i] ?: continue
            var slot = hash(k, 0, k.size) and (keys.size - 1)
            while (keys[slot] != null) slot = (slot + 1) and (keys.size - 1)
            keys[slot] = k
            values[slot] = oldValues[i]
        }
    }

    private companion object {
        fun capacityFor(n: Int): Int {
            var c = 16
            while (c < n * 2) c *= 2
            return c
        }

        fun hash(b: ByteArray, from: Int, to: Int): Int {
            var h = 0
            for (i in from until to) h = 31 * h + b[i]
            return h xor (h ushr 16)
        }
    }
}
