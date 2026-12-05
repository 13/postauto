package app.postauto.core

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

fun LocalDate.toYmd(): Int = year * 10000 + monthValue * 100 + day

/**
 * GTFS measures stop times from "noon minus 12 h" of the service day. That equals midnight except on the two
 * daylight-saving days, where it is 23:00 the evening before (spring) or 01:00 (autumn).
 */
private fun serviceDayBase(day: LocalDate): Instant = day.atTime(12, 0).toInstant(ZONE) - 12.hours

/** Epoch second at which the GTFS clock of [day] starts (00:00:00 in GTFS time). */
fun gtfsBaseEpochSecond(day: LocalDate): Long = serviceDayBase(day).epochSeconds

/** GTFS seconds of a service day → local wall-clock time. */
fun gtfsTime(day: LocalDate, seconds: Int): LocalDateTime =
    (serviceDayBase(day) + seconds.seconds).toLocalDateTime(ZONE)

/** Local wall-clock time → GTFS seconds of the given service day (may be negative or ≥ 24 h). */
fun gtfsSeconds(day: LocalDate, t: LocalDateTime): Int = (t.toInstant(ZONE) - serviceDayBase(day)).inWholeSeconds.toInt()

fun ymdToDate(ymd: Int): LocalDate = LocalDate(ymd / 10000, ymd / 100 % 100, ymd % 100)

/**
 * GTFS calendar.txt + calendar_dates.txt semantics. Weekday bit 0 = Monday … bit 6 = Sunday.
 *
 * [exceptionsOn] gives one date's exceptions (by yyyymmdd): the timetable reads them from its database when a date is
 * first asked for, instead of all of calendar_dates (124k rows for STA, most of the time it took to open the timetable
 * on a phone). Each date's active services are kept once computed; safe to call from several threads.
 */
class ServiceCalendar(
    private val services: Map<Int, Weekly>,
    private val exceptionsOn: (Int) -> List<Exception>,
) {
    constructor(services: Map<Int, Weekly>, exceptions: Map<Int, List<Exception>>) :
        this(services, { ymd: Int -> exceptions[ymd].orEmpty() })

    data class Weekly(val days: Int, val start: Int, val end: Int)

    /** type 1 = service added on that date, 2 = removed. */
    data class Exception(val service: Int, val type: Int)

    private val lock = reentrantLock()
    private val cache = HashMap<Int, IntArray>()

    /** The services running on [date], sorted. The array is shared: callers must not change it. */
    fun active(date: LocalDate): IntArray {
        val ymd = date.toYmd()
        lock.withLock { cache[ymd] }?.let { return it }
        val bit = 1 shl (date.dayOfWeek.value - 1)
        val set = HashSet<Int>()
        for ((id, w) in services) if (w.days and bit != 0 && ymd in w.start..w.end) set.add(id)
        exceptionsOn(ymd).forEach { if (it.type == 1) set.add(it.service) else set.remove(it.service) }
        val result = set.toIntArray().apply { sort() }
        lock.withLock {
            if (cache.size >= MAX_CACHED_DAYS) cache.clear()
            cache[ymd] = result
        }
        return result
    }

    private companion object {
        const val MAX_CACHED_DAYS = 64
    }
}
