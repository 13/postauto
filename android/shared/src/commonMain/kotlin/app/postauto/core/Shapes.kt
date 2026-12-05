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
 */
class ShapeCollector(private val wanted: Set<String>, private val toleranceMeters: Double = SHAPE_TOLERANCE_METERS) {
    /** The distinct geometries; [shapeIndex] points into it. Some may end up unused (a split shape's first part). */
    val geometries = ArrayList<ByteArray>()

    /** shape_id → index into [geometries]. */
    val shapeIndex = HashMap<String, Int>()

    private val dedupe = HashMap<Key, Int>()
    private val seqRange = HashMap<String, Long>()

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

    /** Reads all of [input] (shapes.txt, with its header); [onRows] gets the number of rows read every 50,000 rows. */
    fun read(input: BufferedSource, onRows: (Long) -> Unit = {}) {
        val header = parseCsvLine(input.readLineCapped()?.removePrefix("﻿") ?: return).map { it.trim() }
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
        while (true) {
            val line = input.readLineCapped() ?: break
            if (line.isEmpty()) continue
            if (++rows % 50_000 == 0L) onRows(rows)
            if (!split(line, start, end, cols)) {
                // Quotes inside a field: the general parser, then the same steps.
                val f = parseCsvLine(line, fallback)
                row(f.at(cId), f.at(cLat), 0, f.at(cLat).length, f.at(cLon), 0, f.at(cLon).length, f.at(cSeq), 0, f.at(cSeq).length)
                continue
            }
            val id = line.substring(start[cId], end[cId])
            row(id, line, start[cLat], end[cLat], line, start[cLon], end[cLon], line, start[cSeq], end[cSeq])
        }
        finishShape()
    }

    private fun row(id: String, la: String, la0: Int, la1: Int, lo: String, lo0: Int, lo1: Int, sq: String, sq0: Int, sq1: Int) {
        if (id != cur) {
            finishShape()
            cur = id.takeIf { it in wanted }
            if (cur == null) return
        }
        if (cur == null) return
        val a = parseE5(la, la0, la1) ?: return
        val b = parseE5(lo, lo0, lo1) ?: return
        val s = parseIntOrNull(sq, sq0, sq1) ?: return
        if (n == lat.size) {
            lat = lat.copyOf(n * 2)
            lon = lon.copyOf(n * 2)
            seq = seq.copyOf(n * 2)
        }
        lat[n] = a
        lon[n] = b
        seq[n] = s
        n++
        pointsRead++
    }

    private fun finishShape() {
        val id = cur
        val count = n
        cur = null
        n = 0
        if (id == null || count == 0) return
        var la = lat
        var lo = lon
        var sq = seq
        // Out of order within the run: sorted by sequence.
        if ((1 until count).any { sq[it] < sq[it - 1] }) {
            val order = (0 until count).sortedBy { sq[it] }
            la = IntArray(count) { lat[order[it]] }
            lo = IntArray(count) { lon[order[it]] }
            sq = IntArray(count) { seq[order[it]] }
        }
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
        if (m < 2) return
        val keep = simplifyE5(dLat, dLon, m, toleranceMeters)
        val bytes = ShapeCodec.encode(IntArray(keep.size) { dLat[keep[it]] }, IntArray(keep.size) { dLon[keep[it]] })
        val key = Key(bytes)
        val index = dedupe.getOrPut(key) { geometries.add(bytes); geometries.size - 1 }
        shapeIndex[id] = index
        seqRange[id] = (first.toLong() shl 32) or (last.toLong() and 0xffffffffL)
    }

    /**
     * Splits a CSV line into [cols] fields ([start]/[end] exclusive, quotes stripped). False when a quoted field
     * contains a quote or comma of its own (then the caller uses the general parser).
     */
    private fun split(line: String, start: IntArray, end: IntArray, cols: Int): Boolean {
        var i = 0
        val len = line.length
        var f = 0
        while (f < cols) {
            if (i < len && line[i] == '"') {
                val close = line.indexOf('"', i + 1)
                if (close < 0) return false
                start[f] = i + 1
                end[f] = close
                i = close + 1
                if (i < len && line[i] != ',') return false
            } else {
                var j = i
                while (j < len && line[j] != ',') j++
                start[f] = i
                end[f] = j
                i = j
            }
            f++
            if (i >= len) break
            i++ // the comma
        }
        for (k in f until cols) {
            start[k] = 0
            end[k] = 0
        }
        return true
    }
}

/** A decimal number ("46.49747354", "-11.3") in 1e-5 units, rounded; null when it is not a plain decimal. */
internal fun parseE5(s: String, from: Int, to: Int): Int? {
    var i = from
    var end = to
    while (i < end && s[i] == ' ') i++
    while (end > i && s[end - 1] == ' ') end--
    if (i >= end) return null
    var neg = false
    if (s[i] == '-' || s[i] == '+') {
        neg = s[i] == '-'
        i++
    }
    var whole = 0L
    var digits = 0
    while (i < end && s[i] in '0'..'9') {
        whole = whole * 10 + (s[i] - '0')
        if (++digits > 9) return null
        i++
    }
    var frac = 0L
    var scale = 1L
    if (i < end && s[i] == '.') {
        i++
        while (i < end && s[i] in '0'..'9') {
            if (scale < 10_000_000_000L) {
                frac = frac * 10 + (s[i] - '0')
                scale *= 10
            }
            i++
        }
    }
    if (i != end) return s.substring(from, to).trim().toDoubleOrNull()?.let { (it * ShapeCodec.SCALE).roundToInt() }
    val v = whole * 100_000 + (frac * 100_000 * 2 + scale) / (2 * scale)
    return (if (neg) -v else v).toInt()
}

private fun parseIntOrNull(s: String, from: Int, to: Int): Int? {
    var i = from
    var end = to
    while (i < end && s[i] == ' ') i++
    while (end > i && s[end - 1] == ' ') end--
    if (i >= end || end - i > 9) return null
    var v = 0
    while (i < end) {
        val c = s[i++]
        if (c !in '0'..'9') return null
        v = v * 10 + (c - '0')
    }
    return v
}
