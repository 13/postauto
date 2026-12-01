package app.postauto.ui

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

fun minutesUntil(now: LocalDateTime, t: LocalDateTime): Long = between(now.truncatedToMinutes(), t).inWholeMinutes

@Composable
fun countdown(now: LocalDateTime, t: LocalDateTime): String? {
    val m = minutesUntil(now, t)
    return when {
        m <= 0 -> stringResource(Res.string.now_short)
        m < 60 -> stringResource(Res.string.minutes_short, m)
        else -> null
    }
}

@Composable
fun durationText(d: Duration): String {
    val m = d.inWholeMinutes
    return if (m < 60) stringResource(Res.string.minutes_short, m) else stringResource(Res.string.hours_minutes, m / 60, (m % 60).toString().padStart(2, '0'))
}

@Composable
fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> stringResource(Res.string.today)
    today.plusDays(1) -> stringResource(Res.string.tomorrow)
    else -> date.mediumDate()
}

@Composable
fun transfersText(n: Int): String =
    if (n == 0) stringResource(Res.string.direct) else pluralStringResource(Res.plurals.transfers, n, n)
