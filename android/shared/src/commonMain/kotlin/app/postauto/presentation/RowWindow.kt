package app.postauto.presentation

import kotlinx.datetime.LocalDateTime

/*
 * Which of the loaded rows of a board are shown. A board loads a full page (40 departures, 12 connections) but shows
 * only [INITIAL_ROWS]; "Earlier" and "Later" reveal [STEP_ROWS] more each, from the rows already loaded while there
 * are enough, and fetch more only then. So a tap always adds three rows, also with a line filter: the window counts
 * the rows after filtering. A tap never crosses into another day: "Earlier" first adds the earlier rows of the day
 * already shown (only one if there is one), the next tap the last three of the day before, and so on; "Later" the
 * same way forwards. Days are calendar dates of the planned times, as the day headers show them.
 */

/** Rows a new board shows. */
const val INITIAL_ROWS = 5

/** Rows one "Earlier" or "Later" tap adds. */
const val STEP_ROWS = 3

/**
 * [anchor]: the earliest planned time of the board as loaded (not of the rows "Earlier" added). Rows planned before it
 * are the earlier part, of which the last [before] are shown; of the rows from it on, the first [after].
 */
data class RowWindow(val anchor: LocalDateTime? = null, val before: Int = 0, val after: Int = INITIAL_ROWS)

/** [rows] (already filtered) split at the anchor: the earlier rows and the rest, each in their order. */
private fun <T> split(rows: List<T>, planned: (T) -> LocalDateTime?, anchor: LocalDateTime?): Pair<List<T>, List<T>> {
    if (anchor == null) return emptyList<T>() to rows
    // A row without a planned time (rare) belongs to the board, never to the earlier part.
    return rows.partition { planned(it).let { p -> p != null && p < anchor } }
}

/** The rows [w] shows of [rows]. */
fun <T> windowed(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): List<T> {
    val (early, rest) = split(rows, planned, w.anchor)
    return early.takeLast(w.before) + rest.take(w.after)
}

/** Loaded rows not shown before the first shown one. */
fun <T> hiddenBefore(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): Int =
    (split(rows, planned, w.anchor).first.size - w.before).coerceAtLeast(0)

/** Loaded rows not shown after the last shown one. */
fun <T> hiddenAfter(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): Int =
    (split(rows, planned, w.anchor).second.size - w.after).coerceAtLeast(0)

/** Rows from the start of [rows] planned on the same day as the first one. */
private fun <T> sameDayRun(rows: List<T>, planned: (T) -> LocalDateTime?): Int {
    val day = rows.firstOrNull()?.let(planned)?.date
    return rows.takeWhile { planned(it)?.date == day }.size
}

/** The loaded rows after the shown ones, in order. */
private fun <T> hiddenAfterRows(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): List<T> =
    split(rows, planned, w.anchor).second.drop(w.after)

/** The loaded rows before the shown ones, nearest first. */
private fun <T> hiddenBeforeRows(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): List<T> =
    split(rows, planned, w.anchor).first.dropLast(w.before).asReversed()

/**
 * The loaded rows are enough for one more "Later" tap without fetching: [STEP_ROWS] hidden ones of the next day with
 * hidden rows, or fewer and a later day after them (so that day has no more).
 */
fun <T> laterReady(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): Boolean {
    val hidden = hiddenAfterRows(rows, planned, w)
    val run = sameDayRun(hidden, planned)
    return run >= STEP_ROWS || (run > 0 && hidden.size > run)
}

/** As [laterReady] for "Earlier": [STEP_ROWS] hidden ones of the nearest earlier day, or all of that day's. */
fun <T> earlierReady(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): Boolean {
    val hidden = hiddenBeforeRows(rows, planned, w)
    val run = sameDayRun(hidden, planned)
    return run >= STEP_ROWS || (run > 0 && hidden.size > run)
}

/**
 * The window after "Later": up to [STEP_ROWS] more of the loaded rows, all of one day (fewer if that day has fewer
 * left). A count above what is loaded (a short board) is first cut down, so the next tap shows rows instead of filling
 * an invisible reserve.
 */
fun <T> revealAfter(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): RowWindow {
    val rest = split(rows, planned, w.anchor).second
    val shown = minOf(w.after, rest.size)
    val run = sameDayRun(rest.drop(shown), planned)
    return w.copy(after = maxOf(INITIAL_ROWS, shown + minOf(STEP_ROWS, run)))
}

/** The window after "Earlier": up to [STEP_ROWS] more of the loaded earlier rows, all of one day (the nearest). */
fun <T> revealBefore(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): RowWindow {
    val early = split(rows, planned, w.anchor).first
    val shown = minOf(w.before, early.size)
    val run = sameDayRun(early.dropLast(shown).asReversed(), planned)
    return w.copy(before = shown + minOf(STEP_ROWS, run))
}

/** The anchor of a board as loaded: its earliest planned time. */
fun <T> anchorOf(rows: List<T>, planned: (T) -> LocalDateTime?): LocalDateTime? = rows.mapNotNull(planned).minOrNull()
