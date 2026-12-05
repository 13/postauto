package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.R
import app.postauto.core.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

/** "1 Dec 2026" / "01.12.2026" in the platform's format for the current language. */
fun LocalDateTime.mediumDateShortTime(): String = date.mediumDate() + ", " + hm()

@Composable
fun countdown(now: LocalDateTime, t: LocalDateTime): String? {
    val m = countdownMinutes(now, t) ?: return null
    return if (m == 0L) stringResource(R.string.now_short) else stringResource(R.string.minutes_short, m)
}

@Composable
fun durationText(d: Duration): String {
    val (h, m) = d.parts()
    return if (h == 0L) stringResource(R.string.minutes_short, m) else stringResource(R.string.hours_minutes, h, m.toString().padStart(2, '0'))
}

@Composable
fun dayLabel(date: LocalDate, today: LocalDate): String = when (dayKind(date, today)) {
    DayKind.TODAY -> stringResource(R.string.today)
    DayKind.TOMORROW -> stringResource(R.string.tomorrow)
    DayKind.YESTERDAY -> stringResource(R.string.yesterday)
    DayKind.OTHER -> date.mediumDate()
}

/** A board's day header: "Today", "Tomorrow", "Yesterday, Fri, Dec 4" or "Thu, Dec 3". */
@Composable
fun dayHeaderLabel(date: LocalDate, today: LocalDate): String = when (dayKind(date, today)) {
    DayKind.TODAY -> stringResource(R.string.today)
    DayKind.TOMORROW -> stringResource(R.string.tomorrow)
    DayKind.YESTERDAY -> stringResource(R.string.day_with_date, stringResource(R.string.yesterday), date.weekdayDate())
    DayKind.OTHER -> date.weekdayDate()
}

@Composable
fun transfersText(n: Int): String =
    if (n == 0) stringResource(R.string.direct) else pluralStringResource(R.plurals.transfers, n, n)
