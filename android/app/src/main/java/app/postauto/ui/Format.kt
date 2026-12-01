package app.postauto.ui

import app.postauto.core.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.postauto.R
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.Duration

fun LocalDate.mediumDate(): String = toJavaLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
fun LocalDate.shortDate(): String = toJavaLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))
fun LocalDateTime.mediumDateShortTime(): String =
    toJavaLocalDateTime().format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))

fun minutesUntil(now: LocalDateTime, t: LocalDateTime): Long = between(now.truncatedToMinutes(), t).inWholeMinutes

@Composable
fun countdown(now: LocalDateTime, t: LocalDateTime): String? {
    val m = minutesUntil(now, t)
    return when {
        m <= 0 -> stringResource(R.string.now_short)
        m < 60 -> stringResource(R.string.minutes_short, m)
        else -> null
    }
}

@Composable
fun durationText(d: Duration): String {
    val m = d.inWholeMinutes
    return if (m < 60) stringResource(R.string.minutes_short, m) else stringResource(R.string.hours_minutes, m / 60, m % 60)
}

@Composable
fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> stringResource(R.string.today)
    today.plusDays(1) -> stringResource(R.string.tomorrow)
    else -> date.mediumDate()
}

@Composable
fun transfersText(n: Int): String =
    if (n == 0) stringResource(R.string.direct) else pluralStringResource(R.plurals.transfers, n, n)
