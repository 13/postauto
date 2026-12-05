package app.postauto.core

import okio.BufferedSource
import okio.use

/**
 * Offline station search over German + Italian names (and Ladin aliases, see [LADIN]).
 * Every query word must match the start of a word in the name ("dorf tir bus" → "Dorf Tirol, Busbahnhof");
 * words may also match inside a word as a weaker hit ("bahnhof" → "Busbahnhof"), and longer words may carry
 * one typo ("brixem" → "Brixen"), weakest of all.
 */
class StationIndex(private val stations: Collection<Station>) {

    private class Name(val tokens: Array<String>, val full: String)

    /** [names]: the displayed name first (it gets the language bonus), then the other language, then aliases. */
    private class Entry(val station: Station, val names: Array<Name>)

    private class Hit(val score: Int, val matchedLength: Int, val station: Station)

    /**
     * The normalized names for [search], made on its first call (or [warm]): about 90 ms on a mid-range phone, which
     * opening the app need not wait for, as names by id ([get]) are all a first board needs.
     */
    private val entries: List<Entry> by lazy {
        stations.map { st ->
            val names = (listOf(st.name, st.altName) + ladinAliases(st)).map { n ->
                val full = normalize(n)
                Name(full.split(' ').filter(String::isNotEmpty).toTypedArray(), full)
            }
            Entry(st, names.toTypedArray())
        }
    }
    private val byId: Map<String, Station> = stations.associateBy { it.id }

    val size get() = stations.size

    /** Prepares [search] now (a background thread after opening), so the first keystroke does not wait for it. */
    fun warm() {
        entries
    }

    operator fun get(id: String): Station? = byId[id]

    /**
     * [preferred]: station ids (favourites, recent stops) that go first among matches of the same quality;
     * passed in so the index stays independent of the user's settings.
     */
    fun search(query: String, limit: Int = 30, preferred: Set<String> = emptySet()): List<Station> {
        val q = normalize(query)
        val words = q.split(' ').filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        for (e in entries) {
            var best = 0
            var len = 0
            for (i in e.names.indices) {
                val n = e.names[i]
                val s = score(words, q, n, if (i == 0) DE_BONUS else 0)
                if (s > best || (s == best && s > 0 && n.full.length < len)) { best = s; len = n.full.length }
            }
            if (best > 0) hits += Hit(best, len, e.station)
        }
        return hits
            .sortedWith(
                // score / 10 drops the language bonus: a favourite found by its other-language name still goes first
                compareByDescending<Hit> { it.score / 10 }
                    .thenByDescending { it.station.id in preferred }
                    .thenByDescending { it.score }
                    // the query covers more of a shorter matched name ("sëlva": "Sëlva, La Poza" before "Selva dei Molini, Dorf")
                    .thenBy { it.matchedLength }
                    .thenBy { it.station.name.length }
                    .thenBy { it.station.name },
            )
            .take(limit)
            .map { it.station }
    }

    private fun score(words: List<String>, q: String, name: Name, bonus: Int): Int {
        val tokens = name.tokens
        if (tokens.isEmpty()) return 0
        var s = 0
        var typo = false
        for (w in words) {
            s += when {
                tokens.any { it == w } -> 4
                tokens.any { it.startsWith(w) } -> 3
                tokens.any { it.contains(w) } -> 1
                w.length >= TYPO_MIN && tokens.any { within1(w, w.length, it, it.length) } -> { typo = true; 2 }
                w.length >= TYPO_PREFIX_MIN && tokens.any { prefixWithin1(w, it) } -> { typo = true; 1 }
                else -> return 0
            }
        }
        if (name.full == q) s += 20
        if (name.full.startsWith(q)) s += 6
        // Any typo puts the whole match in a lower tier: it can never outrank a real (even a contains) match.
        return s * 10 + bonus + if (typo) 0 else REAL_MATCH
    }

    companion object {
        private const val DE_BONUS = 2
        private const val REAL_MATCH = 100_000
        private const val TYPO_MIN = 5
        private const val TYPO_PREFIX_MIN = 6

        /**
         * Damerau–Levenshtein distance ≤ 1 between a[0 until al] and b[0 until bl]: one substitution, insertion,
         * deletion or swap of neighbours. Allocation-free; runs per token and keystroke over ~3.5k stations.
         */
        internal fun within1(a: String, al: Int, b: String, bl: Int): Boolean {
            val d = al - bl
            if (d > 1 || d < -1) return false
            var i = 0
            while (i < al && i < bl && a[i] == b[i]) i++
            if (i == al && i == bl) return true
            return when (d) {
                0 -> regionEq(a, i + 1, b, i + 1, al - i - 1) ||
                    (i + 1 < al && a[i] == b[i + 1] && a[i + 1] == b[i] && regionEq(a, i + 2, b, i + 2, al - i - 2))
                1 -> regionEq(a, i + 1, b, i, bl - i) // a has one extra char
                else -> regionEq(a, i, b, i + 1, al - i) // b has one extra char
            }
        }

        /** A prefix of [t] within one edit of [w]: "kastlru" → "kastelruth" (a real prefix like "bolzan" never gets here). */
        internal fun prefixWithin1(w: String, t: String): Boolean {
            for (len in w.length - 1..minOf(w.length + 1, t.length - 1)) {
                if (within1(w, w.length, t, len)) return true
            }
            return false
        }

        private fun regionEq(a: String, ai: Int, b: String, bi: Int, n: Int): Boolean {
            for (k in 0 until n) if (a[ai + k] != b[bi + k]) return false
            return true
        }

        /**
         * Ladin names of Gröden/Gadertal localities, keyed by the German `locality_de` of stations.tsv (or a part of
         * it: "Daunei (Wolkenstein)" → "Daunei (Sëlva)"). STA's feed has no Ladin names, so this is hand-written.
         * Search aliases only: the displayed names stay German/Italian.
         */
        internal val LADIN: Map<String, List<String>> = mapOf(
            "St. Ulrich" to listOf("Urtijëi"),
            "St. Christina in Gröden" to listOf("Santa Cristina Gherdëina", "S. Crestina"),
            "Wolkenstein in Gröden" to listOf("Sëlva"),
            "Wolkenstein" to listOf("Sëlva"),
            "Runggaditsch (Kastelruth)" to listOf("Runcadic"),
            "Pufels (Kastelruth)" to listOf("Bula"),
            "Abtei" to listOf("Badia"),
            "Stern" to listOf("La Ila"),
            "St. Kassian" to listOf("San Ciascian"),
            "Pedratsches" to listOf("Pedraces"),
            "Kolfuschg" to listOf("Calfosch"),
            "Wengen" to listOf("La Val"),
            "St. Martin in Thurn" to listOf("San Martin de Tor"),
            "Campill" to listOf("Lungiarü"),
            "Untermoi" to listOf("Antermëia"),
            "Enneberg" to listOf("Mareo"),
            "Enneberg Pfarre" to listOf("La Pli de Mareo"),
            // Not plain "St. Vigil": "St. Vigil (Kastelruth)" is another village.
            "St. Vigil (Enneberg)" to listOf("Al Plan"),
        )

        private val PART = Regex("""^(.*) \((.*)\)$""")

        /** The German name with its leading locality in Ladin ("St. Ulrich, Antoniusplatz" → "Urtijëi, Antoniusplatz"). */
        private fun ladinAliases(st: Station): List<String> {
            val loc = st.locality
            if (loc.isEmpty()) return emptyList()
            // The German name is the alternative one in an Italian UI.
            val de = listOf(st.name, st.altName).firstOrNull { it.startsWith(loc) } ?: return emptyList()
            val rest = de.substring(loc.length)
            LADIN[loc]?.let { names -> return names.map { it + rest } }
            val m = PART.matchEntire(loc) ?: return emptyList()
            val (place, municipality) = m.destructured
            val places = LADIN[place] ?: listOf(place)
            val municipalities = LADIN[municipality] ?: listOf(municipality)
            if (LADIN[place] == null && LADIN[municipality] == null) return emptyList()
            return places.flatMap { p -> municipalities.map { "$p ($it)$rest" } }
        }

        private val NON_ALNUM = Regex("[^a-z0-9]+")

        fun normalize(s: String): String =
            fold(s).replace(NON_ALNUM, " ")
                .trim()

        /** Reads the bundled `stations.tsv` (station, name_de, name_it, locality_de). */
        /** [italianFirst]: show the Italian name, with the German one as the alternative (Italian UI). */
        fun readTsv(input: BufferedSource, italianFirst: Boolean = false): List<Station> =
            input.use { src ->
                generateSequence { src.readUtf8Line() }.drop(1).mapNotNull { line ->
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
