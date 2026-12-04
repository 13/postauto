package app.postauto.core

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus

/*
 * When a service notice applies. EFA's `infos` carry no validity (only a creation time), and EFA attaches them to the
 * line on every row of a board, so a strike notice for Friday also marked Saturday's buses of the same line. But the
 * info id names the GTFS-RT service alerts it was made from ("sta-ddip-2026-4571730-2026-4571731": alerts
 * "2026-4571730" and "2026-4571731"), whose active periods say when it applies. A notice marks a ride only when the
 * ride's time is inside them.
 */

private val alertIdPattern = Regex("""\d{4}-\d{4,}""")

/** The GTFS-RT alert ids named in an EFA info id ("sta-ddip-2026-4571730-2026-4571731" → 2026-4571730, 2026-4571731). */
fun alertIdsOf(infoId: String?): List<String> = infoId?.let { id -> alertIdPattern.findAll(id).map { it.value }.toList() }.orEmpty()

/**
 * The notice with its [Notice.validity] filled in: the active periods of its GTFS-RT alerts among [alerts] (any of them
 * active counts; an alert without periods is always active); else, when the title or text names dates (see
 * [Strike.dates], a missing year is the one nearest [near]), the whole days from the first to the last of them; else
 * left unknown (null), which applies at any time as before. A validity already set (from a stored alert) is kept.
 */
fun Notice.withValidity(alerts: List<Alert>, near: LocalDate): Notice {
    if (validity != null) return this
    val matched = alerts.filter { it.id in alertIds }
    if (matched.isNotEmpty()) {
        return copy(validity = matched.flatMap { a -> a.periods.ifEmpty { listOf(null to null) } })
    }
    val dates = Strike.dates(title + "\n" + text, near)
    if (dates.isNotEmpty()) {
        val first = dates.min()
        val last = dates.max()
        return copy(validity = listOf(LocalDateTime(first, LocalTime(0, 0)) to LocalDateTime(last.plus(DatePeriod(days = 1)), LocalTime(0, 0))))
    }
    return this
}

/** The notice applies at [t] (an unknown validity applies at any time). */
fun Notice.activeAt(t: LocalDateTime): Boolean =
    validity == null || validity.any { (s, e) -> (s == null || s <= t) && (e == null || t < e) }

/** The notice applies at some time from [from] to [to] (inclusive). */
fun Notice.activeDuring(from: LocalDateTime, to: LocalDateTime): Boolean =
    validity == null || validity.any { (s, e) -> (s == null || s <= to) && (e == null || from < e) }

/** A ride of [line] leaving at [t] gets the notice mark (⚠): the notice was attached to its line and applies then. */
fun Notice.marks(line: String?, t: LocalDateTime?): Boolean =
    line != null && line in lines && (t == null || activeAt(t))

/** Any of [notices] marks a ride of [line] leaving at [t]. */
fun noticeMarks(notices: List<Notice>, line: String?, t: LocalDateTime?): Boolean = notices.any { it.marks(line, t) }
