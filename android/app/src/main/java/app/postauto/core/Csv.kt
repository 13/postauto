package app.postauto.core

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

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
class CsvReader(input: InputStream) {
    private val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16)
    private val header: Map<String, Int>

    init {
        val h = reader.readLine()?.removePrefix("\uFEFF") ?: ""
        header = parseCsvLine(h).mapIndexed { i, s -> s.trim() to i }.toMap()
    }

    fun has(column: String) = column in header

    fun col(column: String): Int = header[column] ?: -1

    fun forEach(onRow: (List<String>) -> Unit) {
        val buf = ArrayList<String>(16)
        while (true) {
            val line = reader.readLine() ?: break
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
