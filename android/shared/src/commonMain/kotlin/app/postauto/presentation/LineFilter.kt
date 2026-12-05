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
 * The departures matching [lines]; an empty set means all lines. A key matches a departure exactly, or, only when no
 * departure on this board has exactly that key, through [fallbackDestination]: live (EFA) and offline (GTFS) boards
 * spell a destination differently, so a key chosen on one would otherwise show nothing on the other.
 */
fun filterDepartures(departures: List<Departure>, lines: Set<String>): List<Departure> {
    if (lines.isEmpty()) return departures
    val onBoard = departures.mapTo(HashSet()) { lineKey(it) }
    val wordsOf = HashMap<String, Set<String>>() // each destination's words, computed once per call
    fun wordsFor(dest: String) = wordsOf.getOrPut(dest) { words(dest) }
    // (line, destination) pairs let through by a key without an exact row on this board.
    val viaFallback = HashSet<Pair<String, String>>()
    for (key in lines) {
        if (key in onBoard) continue
        val line = lineOfKey(key)
        val keyWords = words(key.substringAfter(SEP, ""))
        var best: String? = null
        var bestDiff = Int.MAX_VALUE
        var tied = false
        for (dest in departures.filter { it.line == line }.map { it.destination }.distinct()) {
            val w = wordsFor(dest)
            if (!wordsMatch(keyWords, w)) continue
            val diff = (keyWords - w).size + (w - keyWords).size
            when {
                diff < bestDiff -> { best = dest; bestDiff = diff; tied = false }
                diff == bestDiff -> tied = true
            }
        }
        if (best != null && !tied) viaFallback += line to best
    }
    return departures.filter { lineKey(it) in lines || (it.line to it.destination) in viaFallback }
}

/**
 * Whether two destination spellings can name the same direction: the folded word sets of one contain those of the
 * other (either way round) and the smaller is not empty. "Bahnhof Untermais" matches "Meran, Bahnhof Meran Untermais".
 * Only a candidate test: [filterDepartures] then requires a single best candidate, so "Bozen" never widens to
 * both "Bozen, Bahnhof" and "Bozen, Waltherplatz".
 */
internal fun destinationMatches(stored: String, shown: String): Boolean = wordsMatch(words(stored), words(shown))

private fun wordsMatch(a: Set<String>, b: Set<String>): Boolean =
    a.isNotEmpty() && b.isNotEmpty() && (b.containsAll(a) || a.containsAll(b))

private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

private fun words(s: String): Set<String> = fold(s).split(NON_WORD).filterTo(HashSet()) { it.isNotEmpty() }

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
