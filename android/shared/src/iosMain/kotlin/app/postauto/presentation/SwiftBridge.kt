package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.Station
import app.postauto.core.hm
import app.postauto.data.Favorite
import app.postauto.data.TimetableStore
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toKotlinInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.toNSDate
import platform.Foundation.NSDate

/**
 * Plain methods for Swift (`Bridge.shared.date(t:)` …): extensions on interfaces, on other modules' classes and on
 * Apple classes get less predictable Swift names than methods on an object.
 */
object Bridge {
    /** For SwiftUI's own formatters (Date.FormatStyle) and pickers, in the device time zone. */
    fun date(t: LocalDateTime): NSDate = t.toInstant(TimeZone.currentSystemDefault()).toNSDate()

    fun day(d: LocalDate): NSDate = d.atStartOfDayIn(TimeZone.currentSystemDefault()).toNSDate()

    /** A time picked in SwiftUI, back to local wall-clock time. */
    fun localDateTime(d: NSDate): LocalDateTime = d.toKotlinInstant().toLocalDateTime(TimeZone.currentSystemDefault())

    /** "07:05" */
    fun hm(t: LocalDateTime): String = t.hm()

    fun foundStops(n: NearbyState): List<StationDistance>? = n.foundStops()

    fun legs(d: Details): List<LegStops> = d.legList()

    fun durationParts(c: Connection): DurationParts? = c.durationParts()

    fun minutes(from: LocalDateTime?, to: LocalDateTime?): Long? = minutesBetween(from, to)

    fun countdown(now: LocalDateTime, t: LocalDateTime): Long? = countdownMinutes(now, t)

    fun lineColor(line: String?, mode: Mode): Long = lineColorArgb(line, mode)

    fun distance(meters: Int, separator: String): String = formatDistance(meters, separator)

    fun dayKind(date: LocalDate, today: LocalDate): DayKind = app.postauto.presentation.dayKind(date, today)

    fun delayMinutes(d: Departure): Long? = d.delayMinutes

    fun isReady(s: TimetableStore.Status): Boolean = s is TimetableStore.Status.Ready
}

// Typed watchers: Swift gets each flow's real type instead of `Any?` from the generic watch().

fun MainViewModel.watchState(onEach: (UiState) -> Unit) = state.watch(onEach)
fun MainViewModel.watchScreen(onEach: (Screen) -> Unit) = screen.watch(onEach)
fun MainViewModel.watchDetails(onEach: (Details?) -> Unit) = details.watch(onEach)
fun MainViewModel.watchNow(onEach: (LocalDateTime) -> Unit) = now.watch(onEach)
fun MainViewModel.watchFavorites(onEach: (List<Favorite>) -> Unit) = favorites.watch(onEach)
fun MainViewModel.watchRecents(onEach: (List<Station>) -> Unit) = recents.watch(onEach)
fun MainViewModel.watchNearby(onEach: (NearbyState) -> Unit) = nearby.watch(onEach)
fun MainViewModel.watchReminders(onEach: (Set<String>) -> Unit) = reminders.watch(onEach)
fun MainViewModel.watchDataStatus(onEach: (TimetableStore.Status) -> Unit) = dataStatus.watch(onEach)
fun MainViewModel.watchDataProgress(onEach: (TimetableStore.Progress?) -> Unit) = dataProgress.watch(onEach)
fun MainViewModel.watchDataError(onEach: (String?) -> Unit) = dataError.watch(onEach)
