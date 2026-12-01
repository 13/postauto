package app.postauto.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.postauto.R
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val HM = DateTimeFormatter.ofPattern("HH:mm")

fun LocalDateTime.hm(): String = format(HM)

fun minutesUntil(now: LocalDateTime, t: LocalDateTime): Long = Duration.between(now.withSecond(0).withNano(0), t).toMinutes()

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
    val m = d.toMinutes()
    return if (m < 60) stringResource(R.string.minutes_short, m) else stringResource(R.string.hours_minutes, m / 60, m % 60)
}

@Composable
fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> stringResource(R.string.today)
    today.plusDays(1) -> stringResource(R.string.tomorrow)
    else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}

@Composable
fun transfersText(n: Int): String =
    if (n == 0) stringResource(R.string.direct) else pluralStringResource(R.plurals.transfers, n, n)
