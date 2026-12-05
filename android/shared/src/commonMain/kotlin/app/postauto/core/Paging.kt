package app.postauto.core

import kotlinx.datetime.LocalDateTime

/*
 * Paging backwards with sources that only search forwards (the offline timetable, EFA departures): start a window
 * before the target, page forward and keep what fits. No reverse planner needed.
 */

/** Forward search pages fetched per window before giving up; each continues after the previous page's last departure. */
private const val MAX_PAGES = 12

/** First window before an arrive-by target, then a wider one for rare services (two buses a day). */
private val ARRIVE_BY_WINDOWS_HOURS = listOf(3L, 12L)

/** Fewer results than this in the first window widens it. */
private const val ARRIVE_BY_ENOUGH = 3

/**
 * Connections arriving at or before [by], ordered by departure; the [limit] latest ones (closest to [by]). [search]
 * is a forward search returning up to [pageSize] connections from a time, ordered by departure. Starts [by] − 3 h
 * (widened to 12 h when that finds fewer than three) and pages forward until departures pass [by], so on a busy route
 * the connections right before the target are never cut off by a page limit. Connections that leave earlier and
 * arrive later than another one are dropped, also across pages.
 */
fun connectionsArrivingBy(
    by: LocalDateTime,
    limit: Int,
    pageSize: Int,
    search: (from: LocalDateTime) -> List<Connection>,
): List<Connection> {
    var found: List<Connection> = emptyList()
    // Kept across the windows: a wider one can find less (the planner looks 10 h ahead of its start, so from 12 h
    // before it may see none of the rides the 3 h window found).
    val seen = LinkedHashMap<List<Any?>, Connection>()
    for (hours in ARRIVE_BY_WINDOWS_HOURS) {
        var t = by.minusMinutes(hours * 60)
        for (page in 0 until MAX_PAGES) {
            val cs = search(t)
            cs.filter { c -> c.arrival.planned.let { it != null && it <= by } }.forEach { seen.getOrPut(connectionIdentity(it)) { it } }
            val last = cs.lastOrNull()?.departure?.planned ?: break
            // Later departures cannot arrive in time; a short page is the end of the search.
            if (last >= by || cs.size < pageSize) break
            t = last.plusMinutes(1)
        }
        found = dropDominated(seen.values.toList())
        if (found.size >= ARRIVE_BY_ENOUGH) break
    }
    return found.sortedWith(compareBy({ it.departure.planned }, { it.arrival.planned })).takeLast(limit)
}

/** Same rides at the same times (a connection found by two pages, or by the direct and the planner search). */
internal fun connectionIdentity(c: Connection): List<Any?> = c.legs.map { Triple(it.line, it.from.planned, it.to.planned) }

/**
 * Rows planned strictly before [first], ordered as [fetch] returns them, for an "Earlier" button. [fetch] returns
 * up to [limit] rows from a time on. The page must reach [first]: a full page that ends before it would leave a gap
 * (buses missing between the new rows and the shown ones), so the window is narrowed; a page with nothing before
 * [first] (a quiet stop, or the start of the day's service) widens it, up to [MAX_WINDOW_MINUTES]. Once one window
 * was empty and a wider one too full (the evening before at a busy stop), the window is searched between the two.
 */
suspend fun <T> rowsBefore(
    first: LocalDateTime,
    limit: Int,
    planned: (T) -> LocalDateTime?,
    fetch: suspend (from: LocalDateTime) -> List<T>,
): List<T> {
    var minutes = 60L
    var empty = 0L // widest window known to have nothing before [first]
    var full: Long? = null // narrowest window known not to reach [first]
    while (true) {
        val page = fetch(first.minusMinutes(minutes))
        val before = page.filter { planned(it).let { p -> p != null && p < first } }
        val reaches = page.size < limit || page.any { planned(it).let { p -> p != null && p >= first } }
        if (reaches && before.isNotEmpty()) return before
        if (reaches) empty = minutes else full = minutes
        val f = full
        minutes = when {
            f != null && f - empty <= MIN_WINDOW_MINUTES -> return emptyList() // more than a page within minutes
            f != null && empty > 0 -> (empty + f) / 2
            f != null -> (f / 4).coerceAtLeast(MIN_WINDOW_MINUTES)
            minutes >= MAX_WINDOW_MINUTES -> return emptyList() // nothing within the widest window
            else -> (minutes * 4).coerceAtMost(MAX_WINDOW_MINUTES)
        }
    }
}

private const val MIN_WINDOW_MINUTES = 5L
private const val MAX_WINDOW_MINUTES = 24 * 60L
