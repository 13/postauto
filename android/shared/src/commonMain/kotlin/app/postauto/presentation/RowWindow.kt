package app.postauto.presentation

import kotlinx.datetime.LocalDateTime

/*
 * Which of the loaded rows of a board are shown. A board loads a full page (40 departures, 12 connections) but shows
 * only [INITIAL_ROWS]; "Earlier" and "Later" reveal [STEP_ROWS] more each, from the rows already loaded while there
 * are enough, and fetch more only then. So a tap always adds exactly three rows (fewer only at the end of the
 * service), also with a line filter: the window counts the rows after filtering.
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

/**
 * The window after "Later": [STEP_ROWS] more of the loaded rows (fewer if fewer are loaded). A count above what is
 * loaded (a short board) is first cut down, so the next tap shows rows instead of filling an invisible reserve.
 */
fun <T> revealAfter(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): RowWindow {
    val available = split(rows, planned, w.anchor).second.size
    val shown = minOf(w.after, available)
    return w.copy(after = maxOf(INITIAL_ROWS, shown + minOf(STEP_ROWS, available - shown)))
}

/** The window after "Earlier": [STEP_ROWS] more of the loaded earlier rows (fewer if fewer are loaded). */
fun <T> revealBefore(rows: List<T>, planned: (T) -> LocalDateTime?, w: RowWindow): RowWindow {
    val available = split(rows, planned, w.anchor).first.size
    val shown = minOf(w.before, available)
    return w.copy(before = shown + minOf(STEP_ROWS, available - shown))
}

/** The anchor of a board as loaded: its earliest planned time. */
fun <T> anchorOf(rows: List<T>, planned: (T) -> LocalDateTime?): LocalDateTime? = rows.mapNotNull(planned).minOrNull()
