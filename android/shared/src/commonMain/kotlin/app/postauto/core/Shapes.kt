package app.postauto.core

import okio.BufferedSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

// The street geometry of the timetable's trips (GTFS shapes.txt), stored compactly for the ride map offline.

/** Shape points closer than this to the simplified line are dropped (Douglas–Peucker): invisible on a phone map. */
const val SHAPE_TOLERANCE_METERS = 4.0

/**
 * A polyline in 1e-5 degrees (about 1 m) as a byte string: per point the change of latitude, then of longitude, from
 * the point before (the first from 0), each zigzag-encoded as a varint. About 2–3 bytes a point.
 */
object ShapeCodec {
    const val SCALE = 100_000.0

    fun encode(lat: IntArray, lon: IntArray, n: Int = lat.size): ByteArray {
        val out = ByteArrayBuilder(n * 4 + 8)
        var pLat = 0
        var pLon = 0
        for (i in 0 until n) {
            out.varint(zigzag(lat[i] - pLat))
            out.varint(zigzag(lon[i] - pLon))
            pLat = lat[i]
            pLon = lon[i]
        }
        return out.toByteArray()
    }

    /** The points as [lat, lon] in degrees; a truncated byte string ends after its last whole point. */
    fun decode(bytes: ByteArray): List<Pair<Double, Double>> {
        val (lat, lon, n) = decodeE5(bytes)
        return List(n) { lat[it] / SCALE to lon[it] / SCALE }
    }

    /** The points in 1e-5 degrees, and how many. */
    fun decodeE5(bytes: ByteArray): Triple<IntArray, IntArray, Int> {
        var lat = IntArray(64)
        var lon = IntArray(64)
        var n = 0
        var i = 0
        var cLat = 0
        var cLon = 0
        fun varint(): Long {
            var shift = 0
            var v = 0L
            while (i < bytes.size) {
                val b = bytes[i++].toInt() and 0xff
                v = v or ((b and 0x7f).toLong() shl shift)
                if (b < 0x80) return v
                shift += 7
                if (shift > 35) return -1
            }
            return -1
        }
        while (i < bytes.size) {
            val a = varint()
            if (a < 0) break
            val b = varint()
            if (b < 0) break
            cLat += unzigzag(a.toInt())
            cLon += unzigzag(b.toInt())
            if (n == lat.size) {
                lat = lat.copyOf(n * 2)
                lon = lon.copyOf(n * 2)
            }
            lat[n] = cLat
            lon[n] = cLon
            n++
        }
        return Triple(lat, lon, n)
    }

    private fun zigzag(v: Int): Int = (v shl 1) xor (v shr 31)
    private fun unzigzag(v: Int): Int = (v ushr 1) xor -(v and 1)
}

/** A growable byte array (common code has no ByteArrayOutputStream). */
internal class ByteArrayBuilder(capacity: Int) {
    private var buf = ByteArray(capacity.coerceAtLeast(16))
    private var size = 0

    fun varint(value: Int) {
        var v = value.toLong() and 0xffffffffL
        while (true) {
            if (size == buf.size) buf = buf.copyOf(buf.size * 2)
            if (v < 0x80) {
                buf[size++] = v.toByte()
                return
            }
            buf[size++] = ((v and 0x7f) or 0x80).toByte()
            v = v ushr 7
        }
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

/**
 * Indices of the points of [lat]/[lon] (1e-5 degrees, the first [n]) that Douglas–Peucker keeps at [toleranceMeters];
 * always the first and the last. Iterative, so a long shape cannot overflow the stack.
 */
fun simplifyE5(lat: IntArray, lon: IntArray, n: Int, toleranceMeters: Double = SHAPE_TOLERANCE_METERS): IntArray {
    if (n <= 2) return IntArray(n) { it }
    val ky = 6_371_000.0 * PI / 180 / ShapeCodec.SCALE
    val kx = ky * cos(lat[0] / ShapeCodec.SCALE * PI / 180)
    val keep = BooleanArray(n)
    keep[0] = true
    keep[n - 1] = true
    val stack = IntArray(2 * n + 2)
    var top = 0
    stack[top++] = 0
    stack[top++] = n - 1
    while (top > 0) {
        val b = stack[--top]
        val a = stack[--top]
        if (b - a < 2) continue
        val ax = lon[a] * kx
        val ay = lat[a] * ky
        val dx = lon[b] * kx - ax
        val dy = lat[b] * ky - ay
        val len = sqrt(dx * dx + dy * dy)
        var far = -1
        var farDist = toleranceMeters
        for (i in a + 1 until b) {
            val px = lon[i] * kx - ax
            val py = lat[i] * ky - ay
            val d = if (len == 0.0) sqrt(px * px + py * py) else abs(px * dy - py * dx) / len
            if (d > farDist) {
                far = i
                farDist = d
            }
        }
        if (far >= 0) {
            keep[far] = true
            stack[top++] = a
            stack[top++] = far
            stack[top++] = far
            stack[top++] = b
        }
    }
    var k = 0
    for (i in 0 until n) if (keep[i]) k++
    val out = IntArray(k)
    k = 0
    for (i in 0 until n) if (keep[i]) out[k++] = i
    return out
}

/**
 * Reads shapes.txt as it streams by and keeps each wanted shape simplified ([simplifyE5]) and encoded
 * ([ShapeCodec]); shapes with the same simplified geometry share one entry. Holds only one shape's raw points at a
 * time, so it suits a phone: the file has 9 million points (600 MB), the result a few MB.
 *
 * The STA feed lists the points of a shape together and in order (checked 2026-12-03: 9,469 shapes, none split).
 * A shape whose points come in several runs anyway is put together by sequence: each later run is added before or
 * after what was read of it (runs that interleave their sequence numbers are not sorted into each other).
 *
 * A run too short to make a line (one point) cannot be kept in simplified form, so its raw points wait in [pending]
 * and later runs of the same id join them; each pending id is simplified once at the end of the file. This is what
 * keeps a file that is not grouped by shape_id (a, b, a, b) complete. Grouped files never grow [pending] beyond the
 * odd one-point shape, so memory stays flat.
 */
class ShapeCollector(private val wanted: Set<String>, private val toleranceMeters: Double = SHAPE_TOLERANCE_METERS) {
    /** The distinct geometries; [shapeIndex] points into it. Some may end up unused (a split shape's first part). */
    val geometries = ArrayList<ByteArray>()

    /** shape_id → index into [geometries]. */
    val shapeIndex = HashMap<String, Int>()

    private val dedupe = HashMap<Key, Int>()
    private val seqRange = HashMap<String, Long>()

    /** Raw points (lat, lon, sequence) of ids whose runs so far were too short to keep; see the class comment. */
    private class Raw {
        var lat = IntArray(4)
        var lon = IntArray(4)
        var seq = IntArray(4)
        var n = 0

        fun add(la: IntArray, lo: IntArray, sq: IntArray, count: Int) {
            if (n + count > lat.size) {
                val size = maxOf(n + count, lat.size * 2)
                lat = lat.copyOf(size); lon = lon.copyOf(size); seq = seq.copyOf(size)
            }
            la.copyInto(lat, n, 0, count); lo.copyInto(lon, n, 0, count); sq.copyInto(seq, n, 0, count)
            n += count
        }
    }

    private val pending = HashMap<String, Raw>()

    /** Points read (all rows of wanted shapes) and kept after simplification, for the log. */
    var pointsRead = 0L
        private set

    private class Key(val b: ByteArray) {
        private val h = b.contentHashCode()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is Key && other.b.contentEquals(b)
    }

    // The shape being read.
    private var cur: String? = null
    private var lat = IntArray(4096)
    private var lon = IntArray(4096)
    private var seq = IntArray(4096)
    private var n = 0

    /** The id of the rows being read (wanted or not), as bytes: compared without making a String per row. */
    private var lastId = ByteArray(64)
    private var lastIdLen = -1

    /** Reads all of [input] (shapes.txt, with its header); [onRows] gets the number of rows read every 50,000 rows. */
    fun read(input: BufferedSource, onRows: (Long) -> Unit = {}) {
        val header = parseCsvLine(input.readLineCapped()?.removePrefix("\uFEFF") ?: return).map { it.trim() }
        val cId = header.indexOf("shape_id")
        val cLat = header.indexOf("shape_pt_lat")
        val cLon = header.indexOf("shape_pt_lon")
        val cSeq = header.indexOf("shape_pt_sequence")
        if (cId < 0 || cLat < 0 || cLon < 0 || cSeq < 0) return
        val cols = header.size
        val start = IntArray(cols + 1)
        val end = IntArray(cols + 1)
        var rows = 0L
        val fallback = ArrayList<String>()
        val lines = ByteLines(input)
        while (lines.next()) {
            val b = lines.bytes
            if (lines.start == lines.end) continue
            if (++rows % 50_000 == 0L) onRows(rows)
            if (!split(b, lines.start, lines.end, start, end, cols)) {
                // Quotes inside a field: the general parser, then the same steps on its fields.
                val f = parseCsvLine(b.decodeToString(lines.start, lines.end), fallback)
                val parts = listOf(f.at(cId), f.at(cLat), f.at(cLon), f.at(cSeq)).map { it.encodeToByteArray() }
                val joined = ByteArray(parts.sumOf { it.size })
                val at = IntArray(5)
                parts.forEachIndexed { i, p -> p.copyInto(joined, at[i]); at[i + 1] = at[i] + p.size }
                row(joined, at[0], at[1], at[1], at[2], at[2], at[3], at[3], at[4])
                continue
            }
            row(b, start[cId], end[cId], start[cLat], end[cLat], start[cLon], end[cLon], start[cSeq], end[cSeq])
        }
        finishShape()
        // Ids whose runs never made a line on their own: put each together once, ordered by sequence.
        for ((id, raw) in pending) {
            val (la, lo, sq) = sortedBySequence(raw.lat, raw.lon, raw.seq, raw.n)
            commit(id, la, lo, sq, raw.n)
        }
        pending.clear()
    }

    /** One point: the shape id and its three numbers as ranges of [b]. */
    private fun row(b: ByteArray, id0: Int, id1: Int, la0: Int, la1: Int, lo0: Int, lo1: Int, sq0: Int, sq1: Int) {
        val len = id1 - id0
        if (len != lastIdLen || !sameBytes(b, id0, lastId, len)) {
            finishShape()
            if (lastId.size < len) lastId = ByteArray(len * 2)
            b.copyInto(lastId, 0, id0, id1)
            lastIdLen = len
            cur = b.decodeToString(id0, id1).takeIf { it in wanted }
        }
        if (cur == null) return
        val a = parseE5(b, la0, la1) ?: return
        val c = parseE5(b, lo0, lo1) ?: return
        val s = parseIntOrNull(b, sq0, sq1) ?: return
        if (n == lat.size) {
            lat = lat.copyOf(n * 2)
            lon = lon.copyOf(n * 2)
            seq = seq.copyOf(n * 2)
        }
        lat[n] = a
        lon[n] = c
        seq[n] = s
        n++
        pointsRead++
    }

    private fun sameBytes(a: ByteArray, from: Int, b: ByteArray, len: Int): Boolean {
        for (i in 0 until len) if (a[from + i] != b[i]) return false
        return true
    }

    private fun finishShape() {
        val id = cur
        val count = n
        cur = null
        n = 0
        if (id == null || count == 0) return
        val waiting = pending[id]
        if (waiting != null) {
            waiting.add(lat, lon, seq, count)
            return
        }
        val (la, lo, sq) = sortedBySequence(lat, lon, seq, count)
        if (!commit(id, la, lo, sq, count) && id !in shapeIndex) {
            pending[id] = Raw().apply { add(la, lo, sq, count) }
        }
    }

    /** The first [count] points, ordered by sequence (the arrays themselves when they already are). */
    private fun sortedBySequence(la: IntArray, lo: IntArray, sq: IntArray, count: Int): Triple<IntArray, IntArray, IntArray> {
        if ((1 until count).none { sq[it] < sq[it - 1] }) return Triple(la, lo, sq)
        val order = (0 until count).sortedBy { sq[it] }
        return Triple(IntArray(count) { la[order[it]] }, IntArray(count) { lo[order[it]] }, IntArray(count) { sq[order[it]] })
    }

    /**
     * Joins the sorted run to what was read of [id] before, simplifies, and stores it. False when fewer than two
     * distinct points came out (nothing stored).
     */
    private fun commit(id: String, run: IntArray, runLon: IntArray, runSeq: IntArray, count: Int): Boolean {
        var la = run
        var lo = runLon
        val sq = runSeq
        var first = sq[0]
        var last = sq[count - 1]
        var total = count
        // A further run of a shape already read: before or after it, by sequence.
        val earlier = shapeIndex[id]
        if (earlier != null) {
            val (eLat, eLon, eN) = ShapeCodec.decodeE5(geometries[earlier])
            val range = seqRange[id] ?: 0L
            val eFirst = (range shr 32).toInt()
            val eLast = range.toInt()
            val after = first > eLast || (first >= eFirst && last >= eLast)
            val mLat = IntArray(eN + count)
            val mLon = IntArray(eN + count)
            if (after) {
                eLat.copyInto(mLat, 0, 0, eN); la.copyInto(mLat, eN, 0, count)
                eLon.copyInto(mLon, 0, 0, eN); lo.copyInto(mLon, eN, 0, count)
            } else {
                la.copyInto(mLat, 0, 0, count); eLat.copyInto(mLat, count, 0, eN)
                lo.copyInto(mLon, 0, 0, count); eLon.copyInto(mLon, count, 0, eN)
            }
            la = mLat
            lo = mLon
            total = eN + count
            first = minOf(first, eFirst)
            last = maxOf(last, eLast)
        }
        // Repeated points (a stop listed twice) carry nothing.
        val dLat = IntArray(total)
        val dLon = IntArray(total)
        var m = 0
        for (i in 0 until total) {
            if (m > 0 && la[i] == dLat[m - 1] && lo[i] == dLon[m - 1]) continue
            dLat[m] = la[i]
            dLon[m] = lo[i]
            m++
        }
        if (m < 2) return false
        val keep = simplifyE5(dLat, dLon, m, toleranceMeters)
        val bytes = ShapeCodec.encode(IntArray(keep.size) { dLat[keep[it]] }, IntArray(keep.size) { dLon[keep[it]] })
        val key = Key(bytes)
        val index = dedupe.getOrPut(key) { geometries.add(bytes); geometries.size - 1 }
        shapeIndex[id] = index
        seqRange[id] = (first.toLong() shl 32) or (last.toLong() and 0xffffffffL)
        return true
    }

    /**
     * Splits the line [from] until [to] of [b] into [cols] fields ([start]/[end] exclusive, quotes stripped). False when
     * a quoted field contains a quote or comma of its own (then the caller uses the general parser).
     */
    private fun split(b: ByteArray, from: Int, to: Int, start: IntArray, end: IntArray, cols: Int): Boolean {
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

    private companion object {
        const val QUOTE = '"'.code.toByte()
        const val COMMA = ','.code.toByte()
    }
}

/** No latitude or longitude is beyond this many degrees; anything larger is a bad value, not a point. */
private const val MAX_COORD = 180.0

/**
 * A decimal number ("46.49747354", "-11.3") in bytes [from] until [to] of [s], in 1e-5 units, rounded; null when it is
 * not a finite number within ±180.
 */
internal fun parseE5(s: ByteArray, from: Int, to: Int): Int? {
    var i = from
    var end = to
    while (i < end && s[i] == SPACE) i++
    while (end > i && s[end - 1] == SPACE) end--
    if (i >= end) return null
    var neg = false
    if (s[i] == MINUS || s[i] == PLUS) {
        neg = s[i] == MINUS
        i++
    }
    var whole = 0L
    var digits = 0
    while (i < end) {
        val d = s[i] - ZERO
        if (d !in 0..9) break
        whole = whole * 10 + d
        if (++digits > 9) return null
        i++
    }
    var frac = 0L
    var scale = 1L
    if (i < end && s[i] == DOT) {
        i++
        while (i < end) {
            val d = s[i] - ZERO
            if (d !in 0..9) break
            if (scale < 10_000_000_000L) {
                frac = frac * 10 + d
                scale *= 10
            }
            i++
        }
    }
    // Not a plain decimal ("1e-3", "NaN", "Infinity"): the general parser, but only finite coordinates count.
    if (i != end) {
        val d = s.decodeToString(from, to).trim().toDoubleOrNull() ?: return null
        return if (d.isFinite() && abs(d) <= MAX_COORD) (d * ShapeCodec.SCALE).roundToInt() else null
    }
    val v = whole * 100_000 + (frac * 100_000 * 2 + scale) / (2 * scale)
    return if (v <= MAX_COORD * ShapeCodec.SCALE) (if (neg) -v else v).toInt() else null
}

private fun parseIntOrNull(s: ByteArray, from: Int, to: Int): Int? {
    var i = from
    var end = to
    while (i < end && s[i] == SPACE) i++
    while (end > i && s[end - 1] == SPACE) end--
    if (i >= end || end - i > 9) return null
    var v = 0
    while (i < end) {
        val d = s[i++] - ZERO
        if (d !in 0..9) return null
        v = v * 10 + d
    }
    return v
}

private const val SPACE = ' '.code.toByte()
private const val MINUS = '-'.code.toByte()
private const val PLUS = '+'.code.toByte()
private const val DOT = '.'.code.toByte()
private const val ZERO = '0'.code.toByte()
