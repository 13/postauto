package app.postauto.core

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/*
 * java.time-style helpers over kotlinx-datetime. Arithmetic on LocalDateTime is wall-clock arithmetic
 * (like java.time.LocalDateTime), i.e. done in UTC; zone-aware work uses [ZONE] explicitly.
 */

val ZONE: TimeZone = TimeZone.of("Europe/Rome")

fun nowLocal(): LocalDateTime = Clock.System.now().toLocalDateTime(ZONE)

private fun LocalDateTime.shift(d: Duration): LocalDateTime =
    (toInstant(TimeZone.UTC) + d).toLocalDateTime(TimeZone.UTC)

fun LocalDateTime.plusSeconds(n: Long) = shift(n.seconds)
fun LocalDateTime.minusSeconds(n: Long) = shift(-n.seconds)
fun LocalDateTime.plusMinutes(n: Long) = shift(n.minutes)
fun LocalDateTime.minusMinutes(n: Long) = shift(-n.minutes)
fun LocalDateTime.plusHours(n: Long) = shift(n.hours)
fun LocalDateTime.plusDays(n: Long) = LocalDateTime(date.plusDays(n), time)
fun LocalDateTime.isBefore(o: LocalDateTime) = this < o
fun LocalDateTime.isAfter(o: LocalDateTime) = this > o
fun LocalDateTime.toLocalDate(): LocalDate = date
fun LocalDateTime.toLocalTime(): LocalTime = time
fun LocalDateTime.truncatedToMinutes() = LocalDateTime(date, LocalTime(hour, minute))

fun LocalDate.plusDays(n: Long): LocalDate = plus(DatePeriod(days = n.toInt()))
fun LocalDate.minusDays(n: Long): LocalDate = plusDays(-n)
fun LocalDate.atTime(h: Int, m: Int) = LocalDateTime(this, LocalTime(h, m))
val LocalDate.monthValue: Int get() = month.number
val DayOfWeek.value: Int get() = isoDayNumber

/** Wall-clock difference b − a (like java.time.Duration.between for LocalDateTime). */
fun between(a: LocalDateTime, b: LocalDateTime): Duration = b.toInstant(TimeZone.UTC) - a.toInstant(TimeZone.UTC)

/** Real seconds from [now] until the wall-clock time [at] in [zone] (DST-correct, unlike [between]). Negative if past. */
fun secondsUntil(now: Instant, at: LocalDateTime, zone: TimeZone = ZONE): Long = (at.toInstant(zone) - now).inWholeSeconds

private fun Int.pad2() = toString().padStart(2, '0')

/** "HH:mm" */
fun LocalDateTime.hm(): String = "${hour.pad2()}:${minute.pad2()}"
fun LocalTime.hm(): String = "${hour.pad2()}:${minute.pad2()}"

/** "yyyyMMdd" */
fun LocalDate.basicIso(): String = "$year${monthValue.pad2()}${day.pad2()}"
fun LocalDate.isBefore(o: LocalDate) = this < o
fun LocalDate.isAfter(o: LocalDate) = this > o
