package app.postauto.presentation

import app.postauto.core.Station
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

// Dates for SwiftUI's own formatters (Date.FormatStyle) and pickers, in the device time zone.

fun LocalDateTime.toNSDate(): NSDate = toInstant(TimeZone.currentSystemDefault()).toNSDate()

fun LocalDate.toNSDate(): NSDate = atStartOfDayIn(TimeZone.currentSystemDefault()).toNSDate()

/** A time picked in SwiftUI, back to local wall-clock time. */
fun NSDate.toLocalDateTime(): LocalDateTime = toKotlinInstant().toLocalDateTime(TimeZone.currentSystemDefault())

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
