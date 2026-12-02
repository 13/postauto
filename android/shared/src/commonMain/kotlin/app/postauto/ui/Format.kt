package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.resources.*
import app.postauto.core.*
import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

/** "1 Dec 2026" / "01.12.2026" in the platform's format for the current language. */
expect fun LocalDate.mediumDate(): String

expect fun LocalDate.shortDate(): String

fun LocalDateTime.mediumDateShortTime(): String = date.mediumDate() + ", " + hm()

@Composable
fun countdown(now: LocalDateTime, t: LocalDateTime): String? {
    val m = countdownMinutes(now, t) ?: return null
    return if (m == 0L) stringResource(Res.string.now_short) else stringResource(Res.string.minutes_short, m)
}

@Composable
fun durationText(d: Duration): String {
    val (h, m) = d.parts()
    return if (h == 0L) stringResource(Res.string.minutes_short, m) else stringResource(Res.string.hours_minutes, h, m.toString().padStart(2, '0'))
}

@Composable
fun dayLabel(date: LocalDate, today: LocalDate): String = when (dayKind(date, today)) {
    DayKind.TODAY -> stringResource(Res.string.today)
    DayKind.TOMORROW -> stringResource(Res.string.tomorrow)
    DayKind.OTHER -> date.mediumDate()
}

@Composable
fun transfersText(n: Int): String =
    if (n == 0) stringResource(Res.string.direct) else pluralStringResource(Res.plurals.transfers, n, n)
