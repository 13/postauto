package app.postauto.presentation

import app.postauto.core.Notice

import app.postauto.core.Alert
import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.Station
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.hm
import app.postauto.data.Favorite
import app.postauto.data.TimetableStore
import app.postauto.data.VehicleView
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

    /** The stop picker's suggestions for [target] (see [pickerSuggestions]). */
    fun pickerSuggestions(target: PickTarget, s: UiState, favorites: List<Favorite>, recents: List<app.postauto.core.Station>, nearby: NearbyState): PickerSuggestions =
        app.postauto.presentation.pickerSuggestions(target, s.from, s.to, favorites, recents, nearby)

    /** Search results for the picker of [target] without what the other field holds. */
    fun withoutOtherField(results: List<app.postauto.core.Station>, target: PickTarget, s: UiState): List<app.postauto.core.Station> =
        app.postauto.presentation.withoutOtherField(results, target, s.from, s.to)

    /** The banner's notices: those of [s] for the rows shown that were not swiped away ([dismissed]). */
    fun bannerNotices(s: UiState, dismissed: Map<String, LocalDateTime>): List<Notice> = undismissed(s.shownNotices, dismissed)

    /** The notices behind a departure row's ⚠ and strike chip. */
    fun departureNotices(s: UiState, d: Departure): List<Notice> = s.departureNotices(d)

    /** The notices behind a connection row's ⚠ and strike chip. */
    fun connectionNotices(s: UiState, c: Connection): List<Notice> = s.connectionNotices(c)

    /** The notices behind the strike chip of [leg] in the details sheet ([notices]: the board's). */
    fun legStrikeNotices(notices: List<Notice>, leg: app.postauto.core.Leg): List<Notice> = rideNotices(notices, listOf(leg), strike = true)

    /** [notices] as the notice sheet shows them, with a strike's guaranteed hours to emphasise. */
    fun noticeTexts(notices: List<Notice>): List<NoticeText> = notices.map(::noticeText)

    fun legs(d: Details): List<LegStops> = d.legList()

    fun durationParts(c: Connection): DurationParts? = c.durationParts()

    fun minutes(from: LocalDateTime?, to: LocalDateTime?): Long? = minutesBetween(from, to)

    /** A connection row's rides and walks in order ("221 › 🚶 3 min", see [RowPart]). */
    fun rowParts(c: Connection): List<RowPart> = app.postauto.presentation.rowParts(c)

    /** Whole minutes on foot of a walk leg (see [walkLegMinutes]); null for a ride or a walk without time. */
    fun walkLegMinutes(leg: app.postauto.core.Leg): Int? = app.postauto.presentation.walkLegMinutes(leg)

    fun countdown(now: LocalDateTime, t: LocalDateTime): Long? = countdownMinutes(now, t)

    fun departed(now: LocalDateTime, t: LocalDateTime): Boolean = app.postauto.presentation.departed(now, t)

    fun lineColor(line: String?, mode: Mode): Long = lineColorArgb(line, mode)

    fun distance(meters: Int, separator: String): String = formatDistance(meters, separator)

    fun dayKind(date: LocalDate, today: LocalDate): DayKind = app.postauto.presentation.dayKind(date, today)

    /** The start screen's note while the offline timetable ends within a week or has ended (see [timetableEnd]). */
    fun timetableEnd(status: TimetableStore.Status, today: LocalDate): TimetableEnd? = app.postauto.presentation.timetableEnd(status, today)

    /** The day header before shown departure row [index], or null (see [UiState.departureDayHeaders]). */
    fun departureDayHeader(s: UiState, index: Int): LocalDate? = s.departureDayHeaders[index]

    /** The day header before shown connection row [index], or null. */
    fun connectionDayHeader(s: UiState, index: Int): LocalDate? = s.connectionDayHeaders[index]

    fun delayMinutes(d: Departure): Long? = d.delayMinutes

    fun showNoLiveData(
        tracked: Boolean, cancelled: Boolean, departs: LocalDateTime, now: LocalDateTime, liveBoard: Boolean, timeChosen: Boolean,
    ): Boolean = app.postauto.presentation.showNoLiveData(tracked, cancelled, departs, now, liveBoard, timeChosen)

    fun platformChanged(platform: String?, plannedPlatform: String?): Boolean =
        app.postauto.presentation.platformChanged(platform, plannedPlatform)

    /** The vehicle of ride leg [leg] of the open details, if its position is known. */
    fun vehicle(d: Details, leg: Int): VehicleView? = d.vehicles[leg]

    fun vehicleLine(v: VehicleView): VehicleLine = app.postauto.presentation.vehicleLine(v)

    fun positionIsOld(state: VehicleState): Boolean = app.postauto.presentation.positionIsOld(state)

    /** Row of [stops] the vehicle belongs to, or -1 when it is not in the list. */
    fun vehicleStopIndex(stops: List<StopTime>, state: VehicleState): Int = app.postauto.presentation.vehicleStopIndex(stops, state) ?: -1

    fun alertTitle(a: Alert, lang: String): String = a.title(lang)

    fun alertUntil(a: Alert, now: LocalDateTime): LocalDate? = app.postauto.presentation.alertUntil(a, now)

    fun isReady(s: TimetableStore.Status): Boolean = s is TimetableStore.Status.Ready

    /** The open ride as plain text for the share sheet. */
    fun shareText(d: Details, words: RideWords): String = app.postauto.presentation.shareText(d, words)

    /** The open ride as an image to draw (ShareCardView), made now; nil while nothing has a time. */
    fun rideCard(d: Details, live: Boolean, notices: List<Notice>, words: ShareWords): ShareCard? =
        app.postauto.presentation.rideCard(d, live, notices, app.postauto.core.nowLocal(), words)

    /** The board or connections on screen ([canShareBoard]) as an image; [source] "Live · 15:27" as on screen. */
    fun boardCard(s: UiState, source: String?, words: ShareWords): ShareCard? =
        app.postauto.presentation.boardCard(s, app.postauto.core.nowLocal(), source, words)

    /** The same rows as [boardCard] as text (the image's caption). */
    fun boardShareText(s: UiState, words: ShareWords): String =
        app.postauto.presentation.boardShareText(s, app.postauto.core.nowLocal(), words)

    /** The home screen has a board or connections to share (the Share button shows). */
    fun canShareBoard(s: UiState): Boolean = s.canShareBoard

    /** The open ride's map (stops, lines, vehicles), or nil when fewer than two stops have a position. */
    fun rideMap(d: Details): RideMap? = app.postauto.presentation.rideMap(d)

    /**
     * The card of the selected map element ([selection]; nil: none or gone), on [map] with the lines in [hidden]
     * switched off; [notices]: the board's.
     */
    fun mapCard(d: Details, map: RideMap, hidden: Set<String>, selection: MapSelection?, notices: List<Notice>): MapCard? =
        app.postauto.presentation.mapCard(d, map.copy(others = map.othersShown(hidden)), selection, notices)

    /** A connection's summary for the sheet's header; nil for a departure. */
    fun rideSummary(d: Details): RideSummary? = app.postauto.presentation.rideSummary(d)

    /** "16:12": when reminder [r] rings ("Reminder set for 16:12"). */
    fun reminderTime(r: app.postauto.data.Reminder): String = app.postauto.presentation.reminderTime(r).hm()

    fun stopSelection(key: String): MapSelection = MapSelection.Stop(key)

    fun vehicleSelection(key: String): MapSelection = MapSelection.Vehicle(key)

    /** A calendar entry for the open ride, or nil while it has no times. */
    fun calendarEvent(d: Details, words: RideWords): CalendarEvent? = app.postauto.presentation.calendarEvent(d, words)

    /** Home-screen quick actions for the first favourites. */
    fun shortcuts(favorites: List<Favorite>): List<FavoriteShortcut> = favoriteShortcuts(favorites)

    /** "Send debug log": app and device facts plus the buffered log lines. */
    fun debugReport(app: String, device: String): String = currentDebugReport(app, device)

    /** A diagnostic line from Swift into the shared log (never personal data). */
    fun logInfo(tag: String, message: String) = app.postauto.core.Log.i(tag, message)
}

// Typed watchers: Swift gets each flow's real type instead of `Any?` from the generic watch().

fun MainViewModel.watchState(onEach: (UiState) -> Unit) = state.watch(onEach)
fun MainViewModel.watchScreen(onEach: (Screen) -> Unit) = screen.watch(onEach)
fun MainViewModel.watchDetails(onEach: (Details?) -> Unit) = details.watch(onEach)
fun MainViewModel.watchNow(onEach: (LocalDateTime) -> Unit) = now.watch(onEach)
fun MainViewModel.watchFavorites(onEach: (List<Favorite>) -> Unit) = favorites.watch(onEach)
fun MainViewModel.watchRecents(onEach: (List<Station>) -> Unit) = recents.watch(onEach)
fun MainViewModel.watchNearby(onEach: (NearbyState) -> Unit) = nearby.watch(onEach)
fun MainViewModel.watchWalkToFrom(onEach: (Int?) -> Unit) = walkToFrom.watch(onEach)
fun MainViewModel.watchDismissedNotices(onEach: (Map<String, LocalDateTime>) -> Unit) = dismissedNotices.watch(onEach)
fun MainViewModel.watchHere(onEach: (HereState) -> Unit) = here.watch(onEach)
fun MainViewModel.watchReminders(onEach: (Set<String>) -> Unit) = reminders.watch(onEach)
fun MainViewModel.watchDataStatus(onEach: (TimetableStore.Status) -> Unit) = dataStatus.watch(onEach)
fun MainViewModel.watchDataProgress(onEach: (TimetableStore.Progress?) -> Unit) = dataProgress.watch(onEach)
fun MainViewModel.watchDataError(onEach: (String?) -> Unit) = dataError.watch(onEach)
fun MainViewModel.watchTheme(onEach: (app.postauto.data.ThemeMode) -> Unit) = theme.watch(onEach)
fun MainViewModel.watchStopNames(onEach: (app.postauto.data.StopNames) -> Unit) = stopNames.watch(onEach)
fun MainViewModel.watchReminderLead(onEach: (Int) -> Unit) = reminderLead.watch(onEach)
fun MainViewModel.watchDisruptionAlerts(onEach: (Boolean) -> Unit) = disruptionAlerts.watch(onEach)
