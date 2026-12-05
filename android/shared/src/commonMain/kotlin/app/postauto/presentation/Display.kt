package app.postauto.presentation

import app.postauto.core.Mode
import app.postauto.core.between
import app.postauto.core.hm
import app.postauto.core.plusDays
import app.postauto.core.plusMinutes
import app.postauto.core.truncatedToMinutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.math.absoluteValue
import kotlin.time.Duration

// Display values each native UI turns into its own words and colours.

/** A row due up to this many minutes ago still says "now" (the bus may be at the stop); before that it has left. */
private const val NOW_GRACE_MINUTES = 1L

/**
 * Minutes until [t] for a row's countdown: 0 = "now" (due, or up to a minute past). null = no countdown: an hour or
 * more away, already [departed], or on another day than [now]'s (such rows show their time under a day header).
 * [t] is the live estimate when known.
 */
fun countdownMinutes(now: LocalDateTime, t: LocalDateTime): Long? {
    if (t.date != now.date) return null
    val m = between(now.truncatedToMinutes(), t).inWholeMinutes
    return when {
        m >= 60 || m < -NOW_GRACE_MINUTES -> null
        else -> maxOf(0, m)
    }
}

/** The ride at [t] (the live estimate when known) has left: the row is dimmed and says "departed", no countdown. */
fun departed(now: LocalDateTime, t: LocalDateTime): Boolean =
    between(now.truncatedToMinutes(), t).inWholeMinutes < -NOW_GRACE_MINUTES

/**
 * Whether a live board row soon due has no live data: untracked, not cancelled, not [departed], and not on a board
 * for a chosen time.
 */
fun showNoLiveData(
    tracked: Boolean, cancelled: Boolean, departs: LocalDateTime, now: LocalDateTime, liveBoard: Boolean, timeChosen: Boolean,
): Boolean = liveBoard && !timeChosen && !tracked && !cancelled && departs <= now.plusMinutes(15) && !departed(now, departs)

data class DurationParts(val hours: Long, val minutes: Long)

fun Duration.parts(): DurationParts = inWholeMinutes.let { DurationParts(it / 60, it % 60) }

enum class DayKind { YESTERDAY, TODAY, TOMORROW, OTHER }

fun dayKind(date: LocalDate, today: LocalDate): DayKind = when (date) {
    today -> DayKind.TODAY
    today.plusDays(1) -> DayKind.TOMORROW
    today.plusDays(-1) -> DayKind.YESTERDAY
    else -> DayKind.OTHER
}

/**
 * The day headers of a board's rows: row index → its day, before the first row and before each row on another day
 * than the row above. None when all rows are on one day (the board's time says which). A row without a planned time
 * belongs to the day above.
 */
fun <T> dayHeaders(rows: List<T>, planned: (T) -> LocalDateTime?): Map<Int, LocalDate> {
    val out = LinkedHashMap<Int, LocalDate>()
    var day: LocalDate? = null
    rows.forEachIndexed { i, r ->
        val d = planned(r)?.date ?: return@forEachIndexed
        if (d != day) out[i] = d
        day = d
    }
    return if (out.size > 1) out else emptyMap()
}

private val busPalette = longArrayOf(
    0xFF2B4C7E, 0xFF00796B, 0xFF6A3FA0, 0xFFAD1457,
    0xFF2E7D32, 0xFF0277BD, 0xFF8D4E00, 0xFF455A64,
)

/** Badge colour of a line as 0xAARRGGBB; computed here so every platform gives a line the same colour. */
fun lineColorArgb(line: String?, mode: Mode): Long = when (mode) {
    Mode.TRAIN -> 0xFFB71C1C
    Mode.CABLEWAY -> 0xFF00695C
    Mode.WALK -> 0xFF616161
    else -> busPalette[(line ?: "").hashCode().absoluteValue % busPalette.size]
}

/** "1,4 km" / "1.4 km": [separator] is the UI language's decimal separator. */
fun formatDistance(m: Int, separator: String): String {
    if (m < 1000) return "$m m"
    val tenths = (m + 50) / 100
    return "${tenths / 10}$separator${tenths % 10} km"
}

private val placeholder = Regex("""%(\d+)\$[@s]|%%""")

/** Fills `%1$@` / `%1$s` style placeholders with [args]; `%%` becomes `%`. */
fun fillPlaceholders(template: String, vararg args: String): String = placeholder.replace(template) { m ->
    m.groupValues[1].takeIf { it.isNotEmpty() }?.let { args.getOrNull(it.toInt() - 1) ?: m.value } ?: "%"
}

/** Reminder notification text from its localized [template] ("… %1$@ … %2$@ …": time, stop). */
fun reminderBody(template: String, departure: LocalDateTime, stationName: String): String =
    fillPlaceholders(template, departure.hm(), stationName)
