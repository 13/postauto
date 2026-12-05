package app.postauto.presentation

import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.fold

/*
 * Filtering a departure board by line and direction. The key is the line and the destination as displayed: simple,
 * and what the user sees on the chip. One shared definition, so the app and the widget filter alike.
 */

private const val SEP = "|"

/** Filter key of a departure's line and direction; the line goes first (line names never contain [SEP]). */
fun lineKey(line: String, destination: String): String = line + SEP + destination

fun lineKey(d: Departure): String = lineKey(d.line, d.destination)

/** The line of a filter key made by [lineKey]. */
fun lineOfKey(key: String): String = key.substringBefore(SEP)

/**
 * The departures matching [lines]; an empty set means all lines. A departure matches on its exact key, or on the same
 * line with a destination that [destinationMatches]: live (EFA) and offline (GTFS) boards spell a destination
 * differently, so a key chosen on one would otherwise show nothing on the other.
 */
fun filterDepartures(departures: List<Departure>, lines: Set<String>): List<Departure> {
    if (lines.isEmpty()) return departures
    // Word sets of the stored keys, computed once rather than per departure and key.
    val stored = lines.map { lineOfKey(it) to words(it.substringAfter(SEP, "")) }
    return departures.filter { d ->
        lineKey(d) in lines || stored.any { (line, w) -> line == d.line && wordsMatch(w, words(d.destination)) }
    }
}

/**
 * Whether two destination spellings name the same direction: the folded word sets of one contain those of the other
 * (either way round) and the smaller is not empty. "Bahnhof Untermais" matches "Meran, Bahnhof Meran Untermais", but
 * "Bozen, Bahnhof" does not match "Bozen, Waltherplatz": a shared first word is not enough.
 */
internal fun destinationMatches(stored: String, shown: String): Boolean = wordsMatch(words(stored), words(shown))

private fun wordsMatch(a: Set<String>, b: Set<String>): Boolean =
    a.isNotEmpty() && b.isNotEmpty() && (b.containsAll(a) || a.containsAll(b))

private fun words(s: String): Set<String> =
    fold(s).split(Regex("[^\\p{L}\\p{N}]+")).filterTo(HashSet()) { it.isNotEmpty() }

/** One chip above a departure board. [mode] is a guess (bus) for a selected line not on the loaded board. */
data class LineChip(val key: String, val line: String, val destination: String, val mode: Mode, val selected: Boolean)

/**
 * The chips for a board: one per line and destination on [departures], plus every selected one even if it has no
 * row now, so it can still be unselected. Ordered by line (numerically where possible) then destination, so the
 * chips do not jump around when the board refreshes.
 */
fun lineChips(departures: List<Departure>, selected: Set<String>): List<LineChip> {
    val chips = LinkedHashMap<String, LineChip>()
    departures.forEach { d ->
        val k = lineKey(d)
        if (k !in chips) chips[k] = LineChip(k, d.line, d.destination, d.mode, k in selected)
    }
    selected.filter { it !in chips }.forEach { k ->
        val line = k.substringBefore(SEP)
        chips[k] = LineChip(k, line, k.substringAfter(SEP, ""), Mode.BUS, selected = true)
    }
    return chips.values.sortedWith(compareBy<LineChip>({ it.line.toIntOrNull() ?: Int.MAX_VALUE }, { it.line }, { it.destination }))
}
