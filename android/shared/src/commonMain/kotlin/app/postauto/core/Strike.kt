package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.math.abs

/**
 * What a strike means for one ride, from the strike notice that came with it. A ride without this (null) shows no
 * badge: no strike, the strike does not concern it, the ride is already cancelled, or the notice does not say plainly
 * which hours are guaranteed.
 */
enum class StrikeStatus {
    /** Its trip starts inside a guaranteed band of the minimum service: it runs (to its final stop). */
    GUARANTEED,

    /** During the strike and not shown to be part of the minimum service. */
    MAY_BE_CANCELLED,
}

/** A guaranteed band of the minimum service, in minutes after midnight, [start] inclusive, [end] exclusive. */
data class StrikeBand(val start: Int, val end: Int) {
    operator fun contains(minute: Int) = minute in start until end
}

/**
 * One strike notice, read: the [lines] it was attached to, the [days] it is on, the hours of those days it lasts
 * ([from] until [to], minutes after midnight) and the guaranteed [bands] of the minimum service.
 */
data class StrikeRule(
    val lines: Set<String>,
    val days: Set<LocalDate>,
    val from: Int,
    val to: Int,
    val bands: List<StrikeBand>,
    /** The notice's [Notice.validity] (its GTFS-RT alerts' active periods); null = unknown. */
    val validity: List<Pair<LocalDateTime?, LocalDateTime?>>? = null,
) {
    /** [t] is during the strike (and the notice applies then). */
    fun covers(t: LocalDateTime) = t.date in days && t.minuteOfDay() in from until to &&
        (validity == null || validity.any { (s, e) -> (s == null || s <= t) && (e == null || t < e) })

    /** [t] is during the strike and inside a guaranteed band. */
    fun guarantees(t: LocalDateTime) = covers(t) && bands.any { t.minuteOfDay() in it }
}

/**
 * Strike notices (STA attaches them to every departure and leg via EFA `infos`) turned into "Guaranteed" /
 * "May be cancelled" per ride.
 *
 * The notices say, in German, Italian or English, which hours of the minimum service are guaranteed and that every
 * trip *starting* before the end of such a band reaches its final stop ("Alle Kursfahrten, die vor 9 Uhr bzw. 15 Uhr
 * beginnen, erreichen die Endhaltestelle"). Hence:
 *
 * - A notice is a strike notice when its title or text says so (Streik, sciopero, strike).
 * - It applies to a ride when it was attached to the ride's line (as the notice marks on the board), and the ride's
 *   planned departure at the shown stop is during the strike: on a date named in the notice ("Freitag, 4. Dezember",
 *   "venerdì 4 dicembre", "Friday, 4 December"), else on the day of the board it came with; and inside the strike
 *   hours when the notice gives them ("von 00:00 bis 24:00 Uhr"), else the whole day.
 * - The guaranteed bands are read from the sentence that speaks of the guarantee or minimum service ("zwischen 6 und
 *   9 Uhr sowie zwischen 12 und 15 Uhr", "dalle ore 06:00 alle ore 09:00 e …", "between 6:00 and 9:00 and …"). Only
 *   plausible results count (times within the day, start before end, 1–3 bands that do not overlap and not the whole
 *   day). If none can be read there is no badge at all: bands are never guessed or assumed.
 * - GUARANTEED when the trip's start at its first stop (from the offline timetable: the offline trip, or the strict
 *   match of a live ride, which never picks another bus) is inside a band on a strike day. When the trip is not known,
 *   the departure at the shown stop stands in for it: the trip started at or before it, so a departure inside a band
 *   counts as guaranteed and one outside as may be cancelled (a trip that started inside a band but reaches this stop
 *   after it is then shown as may be cancelled: the safe side).
 * - Otherwise MAY_BE_CANCELLED. Cancelled rides show as cancelled, without a badge. When several strike notices apply,
 *   GUARANTEED only if every one of them says so.
 */
object Strike {
    private val strikeWords = Regex("streik|sciop|strike", RegexOption.IGNORE_CASE)

    /** Words of the sentence that gives the guaranteed hours. */
    private val guaranteeWords = Regex(
        "gewährleist|garantiert|garantie|mindestdienst|mindestfahr|grunddienst|notdienst|" +
            "garanzi|garantit|servizio minimo|servizi minimi|fasce|" +
            "guarantee|minimum service|essential service",
        RegexOption.IGNORE_CASE,
    )

    /** A clock time: "6", "6 Uhr", "06:00", "9.00", "9h"; groups hour and (optional) minutes. */
    private const val T = """(\d{1,2})(?:[:.](\d{2}))?(?:\s*(?:Uhr|h)\b)?"""

    private val bandPatterns = listOf(
        """\bzwischen\s+$T\s+und\s+$T""",
        """\bbetween\s+$T\s+and\s+$T""",
        """\bdalle\s+(?:ore\s+)?$T\s+alle\s+(?:ore\s+)?$T""",
        """\b(?:tra|fra)\s+le\s+(?:ore\s+)?$T\s+e\s+le\s+(?:ore\s+)?$T""",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val periodPatterns = listOf(
        """\bvon\s+$T\s+bis\s+$T""",
        """\bfrom\s+$T\s+(?:to|until|till)\s+$T""",
        """\bdalle\s+(?:ore\s+)?$T\s+alle\s+(?:ore\s+)?$T""",
        """\(\s*$T\s*[-–]\s*$T\s*\)""",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val monthsDe = listOf("januar|jänner", "februar|feber", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember")
    private val monthsIt = listOf("gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre")
    private val monthsEn = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

    private fun alt(months: List<String>) = months.joinToString("|") { "(?:$it)" }

    /** Day, month name, optional year; English month names only capitalised ("may" is a verb). */
    private val datePatterns: List<Pair<Regex, (MatchResult) -> Triple<Int, String, String?>>> = listOf(
        Regex("""\b(\d{1,2})\.\s*(${alt(monthsDe)})(?:\s+(\d{4}))?""", RegexOption.IGNORE_CASE) to
            { m -> Triple(m.groupValues[1].toInt(), m.groupValues[2], m.groupValues[3].ifEmpty { null }) },
        Regex("""\b(\d{1,2})[°º]?\s+(${alt(monthsIt)})(?:\s+(\d{4}))?""", RegexOption.IGNORE_CASE) to
            { m -> Triple(m.groupValues[1].toInt(), m.groupValues[2], m.groupValues[3].ifEmpty { null }) },
        Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(${alt(monthsEn)})(?:\s+(\d{4}))?""") to
            { m -> Triple(m.groupValues[1].toInt(), m.groupValues[2], m.groupValues[3].ifEmpty { null }) },
        Regex("""\b(${alt(monthsEn)})\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:,?\s+(\d{4}))?""") to
            { m -> Triple(m.groupValues[2].toInt(), m.groupValues[1], m.groupValues[3].ifEmpty { null }) },
    )

    fun isStrike(n: Notice): Boolean = strikeWords.containsMatchIn(n.title) || strikeWords.containsMatchIn(n.text)

    /**
     * The guaranteed bands named in the guarantee sentence(s) of [text], sorted; null when there are none or the
     * result is not plausible.
     */
    fun bands(text: String): List<StrikeBand>? {
        val found = sentences(text).filter { guaranteeWords.containsMatchIn(it) }.flatMap { s ->
            bandPatterns.flatMap { p -> p.findAll(s).map { it.range.first to band(it) } }.sortedBy { it.first }.map { it.second }
        }
        if (found.isEmpty() || found.size > 3 || found.any { it == null }) return null
        val bands = found.filterNotNull().distinct().sortedBy { it.start }
        if (bands.zipWithNext().any { (a, b) -> b.start < a.end }) return null
        if (bands.any { it.start == 0 && it.end == DAY }) return null // "guaranteed all day" is no strike band
        return bands
    }

    /**
     * Where [text] names the guaranteed hours ("zwischen 6 und 9 Uhr"), as index ranges into it, for highlighting:
     * the band phrases on lines that speak of the guarantee; none when [bands] cannot read the text.
     */
    fun guaranteeRanges(text: String): List<IntRange> {
        if (bands(text) == null) return emptyList()
        val out = ArrayList<IntRange>()
        var offset = 0
        for (line in text.split('\n')) {
            if (guaranteeWords.containsMatchIn(line)) {
                for (p in bandPatterns) for (m in p.findAll(line)) out += (offset + m.range.first)..(offset + m.range.last)
            }
            offset += line.length + 1
        }
        // Overlapping matches (one phrase read by two patterns): the first one wins.
        val kept = ArrayList<IntRange>()
        for (r in out.sortedBy { it.first }) if (kept.lastOrNull()?.let { r.first <= it.last } != true) kept += r
        return kept
    }

    /** The strike's hours ("von 00:00 bis 24:00 Uhr"), when the strike sentences name exactly one plausible span. */
    fun period(text: String): StrikeBand? {
        val found = sentences(text)
            .filter { strikeWords.containsMatchIn(it) && !guaranteeWords.containsMatchIn(it) }
            .flatMap { s -> periodPatterns.flatMap { p -> p.findAll(s).map(::band) } }
            .distinct()
        return found.singleOrNull()
    }

    /** Dates named in [text] ("4. Dezember", "4 dicembre", "4 December", "December 4"); a missing year is the one nearest [near]. */
    fun dates(text: String, near: LocalDate): Set<LocalDate> {
        val out = LinkedHashSet<LocalDate>()
        for ((re, parts) in datePatterns) for (m in re.findAll(text)) {
            val (day, monthName, year) = parts(m)
            val month = monthOf(monthName) ?: continue
            val d = if (year != null) date(year.toInt(), month, day)
            else listOf(near.year - 1, near.year, near.year + 1).mapNotNull { date(it, month, day) }
                .minByOrNull { abs(it.toEpochDays() - near.toEpochDays()) }
            if (d != null) out += d
        }
        return out
    }

    /**
     * The strike rule of [n], or null when it is no strike notice, concerns no line, or its guaranteed bands cannot be
     * read. [shownOn]: the day of the board the notice came with; the strike day when the notice names none.
     */
    fun rule(n: Notice, shownOn: LocalDate): StrikeRule? {
        if (!isStrike(n) || n.lines.isEmpty()) return null
        val full = n.title + "\n" + n.text
        val bands = bands(n.text) ?: bands(n.title) ?: return null
        val days = dates(full, shownOn).ifEmpty { setOf(shownOn) }
        // The strike hours only on a single day, and only when they hold every band; otherwise the whole day(s).
        val period = period(full)?.takeIf { p -> days.size == 1 && bands.all { it.start >= p.start && it.end <= p.end } }
        return StrikeRule(n.lines.toSet(), days, period?.start ?: 0, period?.end ?: DAY, bands, n.validity)
    }

    fun rules(notices: List<Notice>, shownOn: LocalDate): List<StrikeRule> = notices.mapNotNull { rule(it, shownOn) }

    /**
     * The badge of a ride of [line] planned to leave the shown stop at [departs]; [tripStart] gives the planned start
     * of its trip at its first stop, or null when unknown (only asked when a rule applies). See [Strike].
     */
    fun status(
        rules: List<StrikeRule>,
        line: String?,
        cancelled: Boolean,
        departs: LocalDateTime,
        tripStart: () -> LocalDateTime?,
    ): StrikeStatus? {
        if (cancelled || line.isNullOrEmpty()) return null
        val applies = rules.filter { line in it.lines && it.covers(departs) }
        if (applies.isEmpty()) return null
        // A start after the departure here would be a wrong match: then the departure stands in.
        val start = tripStart()?.takeIf { it <= departs } ?: departs
        return if (applies.all { it.guarantees(start) }) StrikeStatus.GUARANTEED else StrikeStatus.MAY_BE_CANCELLED
    }

    private const val DAY = 24 * 60

    private fun band(m: MatchResult): StrikeBand? {
        val a = minute(m.groupValues[1], m.groupValues[2]) ?: return null
        val b = minute(m.groupValues[3], m.groupValues[4]) ?: return null
        return if (a < b) StrikeBand(a, b) else null
    }

    private fun minute(h: String, m: String): Int? {
        val hour = h.toIntOrNull() ?: return null
        val min = if (m.isEmpty()) 0 else m.toIntOrNull() ?: return null
        if (hour !in 0..24 || min !in 0..59 || (hour == 24 && min != 0)) return null
        return hour * 60 + min
    }

    private fun monthOf(name: String): Int? {
        val n = name.lowercase()
        for (list in listOf(monthsDe, monthsIt, monthsEn)) {
            val i = list.indexOfFirst { alts -> alts.lowercase().split('|').contains(n) }
            if (i >= 0) return i + 1
        }
        return null
    }

    private fun date(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate(y, m, d) }.getOrNull()

    /**
     * Lines, cut further at ". ", "! " or "? " before a capital letter, but not after a bare number ("Freitag,
     * 4. Dezember" stays whole, as does "9 Uhr bzw. 15 Uhr": no capital letter).
     */
    internal fun sentences(text: String): List<String> {
        val out = ArrayList<String>()
        for (line in text.split('\n')) {
            var startAt = 0
            for (i in line.indices) {
                val c = line[i]
                if (c != '.' && c != '!' && c != '?') continue
                if (c == '.' && ordinal(line, i)) continue
                val next = line.getOrNull(i + 1) ?: continue
                val after = line.getOrNull(i + 2) ?: continue
                if (next.isWhitespace() && after.isUpperCase()) {
                    out += line.substring(startAt, i + 1)
                    startAt = i + 2
                }
            }
            out += line.substring(startAt)
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The dot at [dot] ends a bare number ("4." in "4. Dezember"), not a time like "24:00.". */
    private fun ordinal(line: String, dot: Int): Boolean {
        var i = dot - 1
        while (i >= 0 && line[i].isDigit()) i--
        return i < dot - 1 && (i < 0 || line[i].isWhitespace() || line[i] == '(')
    }
}

private fun LocalDateTime.minuteOfDay() = hour * 60 + minute
