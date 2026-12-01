package app.postauto.core

import java.io.InputStream
import java.text.Normalizer

/**
 * Offline station search over German + Italian names.
 * Every query word must match the start of a word in the name ("dorf tir bus" → "Dorf Tirol, Busbahnhof");
 * words may also match inside a word as a weaker hit ("bahnhof" → "Busbahnhof").
 */
class StationIndex(stations: Collection<Station>) {

    private class Entry(val station: Station, val de: List<String>, val it: List<String>, val deFull: String, val itFull: String)

    private val entries: List<Entry> = stations.map {
        val de = normalize(it.name)
        val itn = normalize(it.altName)
        Entry(it, de.split(' ').filter(String::isNotEmpty), itn.split(' ').filter(String::isNotEmpty), de, itn)
    }
    private val byId: Map<String, Station> = stations.associateBy { it.id }

    val size get() = entries.size

    operator fun get(id: String): Station? = byId[id]

    fun search(query: String, limit: Int = 30): List<Station> {
        val q = normalize(query)
        val words = q.split(' ').filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Int, Entry>>()
        for (e in entries) {
            val s = maxOf(score(words, q, e.de, e.deFull, 2), score(words, q, e.it, e.itFull, 0))
            if (s > 0) scored += s to e
        }
        return scored
            .sortedWith(compareByDescending<Pair<Int, Entry>> { it.first }.thenBy { it.second.station.name.length }.thenBy { it.second.station.name })
            .take(limit)
            .map { it.second.station }
    }

    private fun score(words: List<String>, q: String, tokens: List<String>, full: String, bonus: Int): Int {
        if (tokens.isEmpty()) return 0
        var s = 0
        for (w in words) {
            s += when {
                tokens.any { it == w } -> 4
                tokens.any { it.startsWith(w) } -> 3
                tokens.any { it.contains(w) } -> 1
                else -> return 0
            }
        }
        if (full == q) s += 20
        if (full.startsWith(q)) s += 6
        return s * 10 + bonus
    }

    companion object {
        private val DIACRITICS = Regex("\\p{Mn}+")
        private val NON_ALNUM = Regex("[^a-z0-9]+")

        fun normalize(s: String): String =
            Normalizer.normalize(s.lowercase().replace("ß", "ss"), Normalizer.Form.NFD)
                .replace(DIACRITICS, "")
                .replace(NON_ALNUM, " ")
                .trim()

        /** Reads the bundled `stations.tsv` (station, name_de, name_it, locality_de). */
        /** [italianFirst]: show the Italian name, with the German one as the alternative (Italian UI). */
        fun readTsv(input: InputStream, italianFirst: Boolean = false): List<Station> =
            input.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.drop(1).mapNotNull { line ->
                    val p = line.split('\t')
                    val id = p.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val de = p.getOrNull(1).orEmpty()
                    val it = p.getOrNull(2).orEmpty()
                    if (de.isBlank() && it.isBlank()) return@mapNotNull null
                    if (italianFirst) {
                        Station(id, it.ifBlank { de }, de, p.getOrNull(3).orEmpty())
                    } else {
                        Station(id, de.ifBlank { it }, it, p.getOrNull(3).orEmpty())
                    }
                }.toList()
            }

        /** Bundled names first; stations only known from the timetable get their (Italian) GTFS name. */
        fun merge(bundled: List<Station>, timetable: List<Station>): List<Station> {
            val ids = bundled.mapTo(HashSet()) { it.id }
            return bundled + timetable.filter { it.id !in ids && it.name.isNotBlank() }
        }
    }
}
